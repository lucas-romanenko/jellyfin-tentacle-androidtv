package org.jellyfin.androidtv.auth.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.auth.model.Server
import org.jellyfin.androidtv.auth.store.AuthenticationPreferences
import org.jellyfin.androidtv.auth.store.AuthenticationStore
import org.jellyfin.androidtv.preference.PreferencesRepository
import org.jellyfin.androidtv.preference.TelemetryPreferences
import org.jellyfin.androidtv.preference.constant.UserSelectBehavior.DISABLED
import org.jellyfin.androidtv.preference.constant.UserSelectBehavior.LAST_USER
import org.jellyfin.androidtv.preference.constant.UserSelectBehavior.SPECIFIC_USER
import org.jellyfin.androidtv.telemetry.TelemetryService
import org.jellyfin.androidtv.ui.home.HomeTiming
import org.jellyfin.androidtv.util.EmbyCompatInterceptor
import org.jellyfin.androidtv.util.sdk.forUser
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.clientLogApi
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import org.tentacle.server.core.model.ServerType
import org.tentacle.server.emby.EmbyApiClient
import org.tentacle.server.emby.socket.EmbyWebSocketClient
import timber.log.Timber
import java.util.UUID

data class Session(
	val userId: UUID,
	val serverId: UUID,
	val accessToken: String,
)

enum class SessionRepositoryState {
	READY,
	RESTORING_SESSION,
	SWITCHING_SESSION,
}

interface SessionRepository {
	val currentSession: StateFlow<Session?>
	val state: StateFlow<SessionRepositoryState>

	/** The sign-in that failed only because the server didn't answer. It is still good: see [retryUnanswered]. */
	val unanswered: StateFlow<Session?>

	suspend fun restoreSession(destroyOnly: Boolean)
	suspend fun switchCurrentSession(serverId: UUID, userId: UUID): Boolean

	/** Signs [session] in again, only if it is still the unanswered one and nobody signed in meanwhile. */
	suspend fun signInAgain(session: Session): Boolean
	fun destroyCurrentSession()
}

/**
 * Signs in again once the server answers, for as long as this runs. A TV box is often up before
 * its network or VPN is, and that is no reason to ask who is watching.
 * Nothing is tried while [allowed] is false (someone is typing a password or a PIN).
 */
suspend fun SessionRepository.retryUnanswered(waitMs: Long = 3_000, allowed: (Session) -> Boolean) {
	while (true) {
		val session = unanswered.filterNotNull().first()
		delay(waitMs)
		if (state.value != SessionRepositoryState.READY || unanswered.value != session || !allowed(session)) continue
		// Not cancellable: half a switch would leave the state at SWITCHING_SESSION
		withContext(NonCancellable) { signInAgain(session) }
	}
}

/** A 401 is an answer; no answer, or a server that is still starting (5xx), is not. */
internal fun ApiClientException.isNoAnswer() = this !is InvalidStatusException || status >= 500

class SessionRepositoryImpl(
	private val authenticationPreferences: AuthenticationPreferences,
	private val authenticationStore: AuthenticationStore,
	private val userApiClient: ApiClient,
	private val preferencesRepository: PreferencesRepository,
	private val defaultDeviceInfo: DeviceInfo,
	private val userRepository: UserRepository,
	private val serverRepository: ServerRepository,
	private val telemetryPreferences: TelemetryPreferences,
	private val embyApiClient: EmbyApiClient,
	private val embyCompatInterceptor: EmbyCompatInterceptor,
	private val embyWebSocketClient: EmbyWebSocketClient,
) : SessionRepository {
	private val currentSessionMutex = Mutex()
	private val _currentSession = MutableStateFlow<Session?>(null)
	override val currentSession = _currentSession.asStateFlow()
	private val _state = MutableStateFlow(SessionRepositoryState.READY)
	override val state = _state.asStateFlow()
	private val _unanswered = MutableStateFlow<Session?>(null)
	override val unanswered = _unanswered.asStateFlow()

	override suspend fun restoreSession(destroyOnly: Boolean): Unit = withContext(NonCancellable) {
		currentSessionMutex.withLock {
			Timber.i("Restoring session")

			_state.value = SessionRepositoryState.RESTORING_SESSION

			val alwaysAuthenticate = authenticationPreferences[AuthenticationPreferences.alwaysAuthenticate]
			val autoLoginBehavior = authenticationPreferences[AuthenticationPreferences.autoLoginUserBehavior]

			when {
				alwaysAuthenticate -> destroyCurrentSession()
				autoLoginBehavior == DISABLED -> destroyCurrentSession()
				autoLoginBehavior == LAST_USER && !destroyOnly -> setCurrentSession(createLastUserSession())
				autoLoginBehavior == SPECIFIC_USER && !destroyOnly -> {
					val serverId = authenticationPreferences[AuthenticationPreferences.autoLoginServerId].toUUIDOrNull()
					val userId = authenticationPreferences[AuthenticationPreferences.autoLoginUserId].toUUIDOrNull()
					if (serverId != null && userId != null) setCurrentSession(createUserSession(serverId, userId))
				}
			}

			_state.value = SessionRepositoryState.READY
		}
	}

	// One switch at a time: a card tap and the background retry must not overlap
	override suspend fun switchCurrentSession(serverId: UUID, userId: UUID): Boolean =
		currentSessionMutex.withLock { switchLocked(serverId, userId) }

	override suspend fun signInAgain(session: Session): Boolean = currentSessionMutex.withLock {
		if (_unanswered.value != session || currentSession.value != null) return@withLock false
		switchLocked(session.serverId, session.userId)
	}

	private suspend fun switchLocked(serverId: UUID, userId: UUID): Boolean {
		// No change in user - don't switch
		if (currentSession.value?.userId == userId) {
			Timber.d("Current session user is the same as the requested user")
			return false
		}

		_state.value = SessionRepositoryState.SWITCHING_SESSION
		Timber.i("Switching current session to user $userId")

		val session = createUserSession(serverId, userId)
		if (session == null) {
			Timber.w("Could not switch to non-existing session for user $userId")
			_state.value = SessionRepositoryState.READY
			return false
		}

		val switched = setCurrentSession(session)
		_state.value = SessionRepositoryState.READY
		return switched
	}

	override fun destroyCurrentSession() {
		Timber.i("Destroying current session")

		embyCompatInterceptor.setOnTokenExpired(null)
		embyWebSocketClient.forceDisconnect()
		userRepository.setCurrentUser(null)
		serverRepository.setCurrentServer(null)
		_currentSession.value = null
		_unanswered.value = null
		_state.value = SessionRepositoryState.READY
	}

	private suspend fun setCurrentSession(session: Session?): Boolean {
		var server: Server? = null

		if (session != null) {
			// No change in session - don't switch
			if (currentSession.value?.userId == session.userId) return true

			// Update last active user
			authenticationPreferences[AuthenticationPreferences.lastServerId] = session.serverId.toString()
			authenticationPreferences[AuthenticationPreferences.lastUserId] = session.userId.toString()

			// Pre-register interceptor so early API calls (e.g. Branding) are patched
			val storeServer = authenticationStore.getServer(session.serverId)
			if (storeServer != null && storeServer.serverType == ServerType.EMBY) {
				embyCompatInterceptor.setServerType(ServerType.EMBY)
				embyCompatInterceptor.setUserId(session.userId.toString())
				embyCompatInterceptor.registerEmbyServer(storeServer.address, session.userId.toString(), session.accessToken)
			}

			// Check if server version is supported
			HomeTiming.mark("session: server check")
			server = serverRepository.getServer(session.serverId, true)
			HomeTiming.mark("session: server check done")
			if (server == null || !server.versionSupported) {
				_unanswered.value = null
				return false
			}
		}

		val deviceInfo = session?.let { defaultDeviceInfo.forUser(it.userId) } ?: defaultDeviceInfo
		Timber.i("Updating current session. userId=${session?.userId} server=${server?.serverVersion}")

		if (session == null) {
			embyCompatInterceptor.setServerType(ServerType.JELLYFIN)
			embyCompatInterceptor.setUserId(null)
			embyCompatInterceptor.setOnTokenExpired(null)
			userApiClient.applySession(null, deviceInfo)
			embyWebSocketClient.forceDisconnect()
			embyApiClient.reset()
			userRepository.setCurrentUser(null)
			serverRepository.setCurrentServer(null)
			preferencesRepository.onSessionChanged()
			TelemetryService.clearServerContext()
			telemetryPreferences[TelemetryPreferences.serverType] = ""
			telemetryPreferences[TelemetryPreferences.serverVersion] = ""
		} else {
			embyCompatInterceptor.setServerType(server!!.serverType)
			embyCompatInterceptor.setUserId(session.userId.toString())
			embyCompatInterceptor.setOnTokenExpired { destroyCurrentSession() }
			when (server.serverType) {
				ServerType.EMBY -> {
					val storeServer = authenticationStore.getServer(session.serverId) ?: return false
					embyApiClient.configure(
						baseUrl = storeServer.address,
						accessToken = session.accessToken,
						userId = session.userId.toString(),
					)
					// Also configure the Jellyfin SDK client so shared components
					// (DisplayPreferences, SocketHandler, UserViews, etc.) can reach the server.
					// Emby accepts the X-Emby-Authorization header format used by the SDK.
					userApiClient.update(
						baseUrl = storeServer.address,
						accessToken = session.accessToken,
						deviceInfo = deviceInfo,
					)
					val embyUser = try {
						withContext(Dispatchers.IO) { embyApiClient.validateCurrentUser() }
					} catch (err: Exception) {
						Timber.e(err, "Unable to authenticate: bad response when getting Emby user info")
						destroyCurrentSession()
						return false
					}
					preferencesRepository.onSessionChanged()
					@Suppress("DEPRECATION")
					val jellyfinUser = org.jellyfin.sdk.model.api.UserDto(
						id = session.userId,
						name = embyUser.name,
						serverId = server.id.toString(),
						primaryImageTag = embyUser.primaryImageTag,
						hasPassword = embyUser.hasPassword ?: false,
						hasConfiguredPassword = embyUser.hasConfiguredPassword ?: false,
						hasConfiguredEasyPassword = false,
					)
					userRepository.setCurrentUser(jellyfinUser)
					serverRepository.setCurrentServer(server)
					}
				ServerType.JELLYFIN -> {
					val applied = userApiClient.applySession(session, deviceInfo)
					if (!applied) {
						userRepository.setCurrentUser(null)
						serverRepository.setCurrentServer(null)
						preferencesRepository.onSessionChanged()
						_unanswered.value = null
						return false
					}
					try {
						HomeTiming.mark("session: user request")
						val user = withContext(Dispatchers.IO) {
							userApiClient.userApi.getCurrentUser().content
						}
						HomeTiming.mark("session: user answered")
						preferencesRepository.onSessionChanged()
						userRepository.setCurrentUser(user)
						serverRepository.setCurrentServer(server)
							} catch (err: ApiClientException) {
						Timber.e(err, "Unable to authenticate: bad response when getting user info")
						destroyCurrentSession()
						if (err.isNoAnswer()) _unanswered.value = session
						return false
					}
					val crashReportUrl = userApiClient.clientLogApi.logFileUrl()
					telemetryPreferences[TelemetryPreferences.crashReportUrl] = crashReportUrl
					telemetryPreferences[TelemetryPreferences.crashReportToken] = session.accessToken
				}
			}
		}
		_currentSession.value = session
		_unanswered.value = null

		if (server != null) {
			val type = server.serverType.name
			val version = server.version ?: "unknown"
			TelemetryService.updateServerContext(type, version)
			telemetryPreferences[TelemetryPreferences.serverType] = type
			telemetryPreferences[TelemetryPreferences.serverVersion] = version
		}

		return true
	}

	private fun createLastUserSession(): Session? {
		val lastUserId = authenticationPreferences[AuthenticationPreferences.lastUserId].toUUIDOrNull()
		val lastServerId = authenticationPreferences[AuthenticationPreferences.lastServerId].toUUIDOrNull()

		return if (lastUserId != null && lastServerId != null) createUserSession(lastServerId, lastUserId)
		else null
	}

	private fun createUserSession(serverId: UUID, userId: UUID): Session? {
		val account = authenticationStore.getUser(serverId, userId)
		if (account?.accessToken == null) return null

		return Session(
			userId = userId,
			serverId = serverId,
			accessToken = account.accessToken
		)
	}

	private fun ApiClient.applySession(session: Session?, newDeviceInfo: DeviceInfo = defaultDeviceInfo): Boolean {
		if (session == null) {
			update(
				baseUrl = null,
				accessToken = null,
				deviceInfo = newDeviceInfo,
			)
		} else {
			val server = authenticationStore.getServer(session.serverId)
				?: return false

			update(
				baseUrl = server.address,
				accessToken = session.accessToken,
				deviceInfo = newDeviceInfo,
			)
		}

		return true
	}
}
