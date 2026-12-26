package org.jellyfin.androidtv.data.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.ui.playback.rethrowIfCancelled
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.api.client.extensions.userViewsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.CollectionType
import timber.log.Timber
import java.util.UUID

interface UserViewsRepository {
	val views: Flow<Collection<BaseItemDto>>
	val allViews: Flow<Collection<BaseItemDto>>

	/**
	 * The libraries Jellyfin records Live TV into (GET /LiveTv/Recordings/Folders): a
	 * library on the recording folder is a plain folder library to the server, and
	 * opening it as one showed a different recordings page than Live TV's own.
	 */
	val recordingFolderIds: StateFlow<Set<UUID>>

	fun isRecordingFolder(id: UUID?): Boolean = id != null && id in recordingFolderIds.value

	/**
	 * Waits until the server has named [recordingFolderIds], [timeoutMs] at most: a launcher card
	 * opens a library before anything else asked for them.
	 */
	suspend fun awaitRecordingFolders(timeoutMs: Long = 3_000L)

	fun isSupported(collectionType: CollectionType?): Boolean
	fun allowViewSelection(collectionType: CollectionType?): Boolean
	fun allowGridView(collectionType: CollectionType?): Boolean
}

/**
 * What [load] gives, asked again when the server didn't answer: these lists are kept until the
 * user changes, so one failed request left the libraries menu empty until the app was restarted.
 * [empty] stands in meanwhile. An answer that refuses (4xx) is final.
 */
internal fun <T> untilLoaded(
	what: String,
	empty: T,
	firstWaitMs: Long = 2_000L,
	maxWaitMs: Long = 300_000L,
	load: suspend () -> T,
): Flow<T> = flow {
	var wait = firstWaitMs
	while (true) {
		val result = runCatching { load() }
		val error = result.exceptionOrNull()
		if (error == null) {
			emit(result.getOrThrow())
			return@flow
		}
		error.rethrowIfCancelled()
		Timber.w(error, "Failed to get %s", what)
		if (wait == firstWaitMs) emit(empty)
		if (error is InvalidStatusException && error.status in 400..499) return@flow
		delay(wait)
		wait = (wait * 2).coerceAtMost(maxWaitMs)
	}
}

class UserViewsRepositoryImpl(
	private val api: ApiClient,
	private val sessionRepository: SessionRepository,
	private val userRepository: UserRepository,
) : UserViewsRepository {
	private val scope = CoroutineScope(Dispatchers.IO)

	// Re-fetch views whenever the active user changes
	private val sessionChange = sessionRepository.currentSession
		.filterNotNull()
		.distinctUntilChangedBy { it.userId }

	override val views: Flow<Collection<BaseItemDto>> = sessionChange
		.flatMapLatest {
			untilLoaded("user views", emptyList()) {
				val views by api.userViewsApi.getUserViews(includeHidden = false)
				views.items.filter { isSupported(it.collectionType) }
			}.flowOn(Dispatchers.IO)
		}
		.combine(userRepository.currentUser) { views, user ->
			val excludes = user?.configuration?.myMediaExcludes.orEmpty().toSet()
			if (excludes.isEmpty()) views
			else views.filter { it.id !in excludes }
		}
		.shareIn(scope, SharingStarted.Lazily, replay = 1)

	override val allViews: Flow<Collection<BaseItemDto>> = sessionChange
		.flatMapLatest {
			untilLoaded("all user views", emptyList()) {
				val views by api.userViewsApi.getUserViews(includeHidden = true)
				views.items.filter { isSupported(it.collectionType) }
			}
		}.flowOn(Dispatchers.IO).shareIn(scope, SharingStarted.Lazily, replay = 1)

	// null until the first answer (or failure)
	private val loadedRecordingFolderIds: StateFlow<Set<UUID>?> = sessionChange
		.flatMapLatest { session ->
			// No Live TV, or the server can't say: every library opens as before.
			untilLoaded("the recording folders", emptySet()) {
				val folders by api.liveTvApi.getRecordingFolders(userId = session.userId)
				// Only a library without a type, as Jellyfin makes for its recordings. Its movie or
				// series recording path can be the folder of someone's Movies or Shows library:
				// then it names that whole library here, and the films must stay reachable.
				folders.items.filter { it.collectionType == null }.map { it.id }.toSet()
			}
		}.flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, null)

	override val recordingFolderIds: StateFlow<Set<UUID>> = loadedRecordingFolderIds
		.map { it.orEmpty() }.stateIn(scope, SharingStarted.Eagerly, emptySet())

	override fun isRecordingFolder(id: UUID?): Boolean = id != null && id in loadedRecordingFolderIds.value.orEmpty()

	override suspend fun awaitRecordingFolders(timeoutMs: Long) {
		withTimeoutOrNull(timeoutMs) { loadedRecordingFolderIds.first { it != null } }
	}

	override fun isSupported(collectionType: CollectionType?) = collectionType !in unsupportedCollectionTypes
	override fun allowViewSelection(collectionType: CollectionType?) = collectionType !in disallowViewSelectionCollectionTypes
	override fun allowGridView(collectionType: CollectionType?) = collectionType !in disallowGridViewCollectionTypes

	private companion object {
		private val unsupportedCollectionTypes = arrayOf(
			CollectionType.BOOKS,
			CollectionType.FOLDERS
		)

		private val disallowViewSelectionCollectionTypes = arrayOf(
			CollectionType.LIVETV,
			CollectionType.MUSIC,
			CollectionType.PHOTOS,
		)

		private val disallowGridViewCollectionTypes = arrayOf(
			CollectionType.LIVETV,
			CollectionType.MUSIC
		)
	}
}
