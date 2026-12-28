package org.jellyfin.androidtv.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.sdk.api.client.ApiClient
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Replays of what a Live TV channel aired (Tentacle plugin, /TentacleDiscover/CatchUp, server
 * #867). Which channels can replay is asked once per guide load and kept here, so the guide's rows
 * (and the player's guide) look it up in a map, nothing per programme.
 */
class CatchUpRepository(
	private val api: ApiClient,
	private val userRepository: UserRepository,
	httpClient: OkHttpClient,
) {
	// A replay start waits for the provider's first answer on the server
	private val client: OkHttpClient = httpClient.newBuilder()
		.connectTimeout(5, TimeUnit.SECONDS)
		.readTimeout(30, TimeUnit.SECONDS)
		.callTimeout(35, TimeUnit.SECONDS)
		.build()

	/** Jellyfin channel id (no dashes, lower case) → days the provider keeps; the last answer. */
	@Volatile
	private var channels: Map<String, Int> = emptyMap()

	/** Whose channels [channels] are: another profile or server signed in since means none known. */
	@Volatile
	private var owner: UUID? = null

	private val current get() = channels.takeIf { owner != null && owner == userRepository.currentUser.value?.id } ?: emptyMap()

	/** Whether the server answered once for the person signed in (else the live player asks itself). */
	val known: Boolean get() = owner != null && owner == userRepository.currentUser.value?.id

	/** How many days [channelId] can replay, or null when it can't (or nobody asked yet). */
	fun daysFor(channelId: UUID?): Int? = channelId?.let { current[catchUpKey(it.toString())] }

	fun daysFor(channelId: String?): Int? = channelId?.let { current[catchUpKey(it)] }

	/** Asks again which of this person's channels can replay. False: no answer (the last one stays). */
	suspend fun refreshChannels(): Boolean = withContext(Dispatchers.IO) {
		val asker = userRepository.currentUser.value?.id
		try {
			call(Request.Builder().url(url("/TentacleDiscover/CatchUp/Channels")).get().build()) { code, body ->
				when (code) {
					200 -> {
						channels = catchUpChannelMap(multiViewJson.decodeFromString<CatchUpChannels>(body))
						owner = asker
						true
					}
					// An older plugin without replays: none
					404 -> {
						channels = emptyMap()
						owner = asker
						true
					}
					else -> false
				}
			}
		} catch (e: Exception) {
			Timber.d(e, "Catch-up channels unavailable")
			false
		}
	}

	/** What [channelId] aired that can still be replayed, newest first. Null: no answer. */
	suspend fun programmes(channelId: String): CatchUpProgrammes? = withContext(Dispatchers.IO) {
		try {
			val id = catchUpKey(channelId)
			call(Request.Builder().url(url("/TentacleDiscover/CatchUp/Programmes") + "&itemId=$id").get().build()) { code, body ->
				if (code == 200) multiViewJson.decodeFromString<CatchUpProgrammes>(body) else null
			}
		} catch (e: Exception) {
			Timber.w(e, "Catch-up programmes unavailable")
			null
		}
	}

	/** Opens a replay of [channelId] from [start] to [end] (epoch s). */
	suspend fun start(channelId: String, start: Long, end: Long, title: String): CatchUpAnswer = withContext(Dispatchers.IO) {
		try {
			val body = multiViewJson.encodeToString(CatchUpStartBody(catchUpKey(channelId), start, end, title))
				.toRequestBody("application/json".toMediaType())
			call(Request.Builder().url(url("/TentacleDiscover/CatchUp")).post(body).build()) { code, text ->
				if (code in 200..299) {
					runCatching { CatchUpAnswer(replay = multiViewJson.decodeFromString<CatchUpReplay>(text)) }
						.getOrElse { CatchUpAnswer(status = code) }
				} else {
					CatchUpAnswer(error = detailOf(text), status = code)
				}
			}
		} catch (e: Exception) {
			Timber.w(e, "Catch-up start failed")
			CatchUpAnswer(unreachable = true)
		}
	}

	/** The replay's picture from [at] (epoch s, floored to the minute by the server). Anonymous. */
	fun streamUrl(replayId: String, at: Long): String {
		val baseUrl = api.baseUrl?.trimEnd('/') ?: error("API base URL not set")
		return "$baseUrl/TentacleDiscover/CatchUp/$replayId/Stream?at=$at"
	}

	private fun <T> call(request: Request, read: (Int, String) -> T): T =
		client.newCall(request).execute().use { response -> read(response.code, response.body?.string().orEmpty()) }

	private fun url(path: String): String {
		val baseUrl = api.baseUrl?.trimEnd('/') ?: error("API base URL not set")
		val userId = userRepository.currentUser.value?.id ?: error("User ID not set")
		val token = api.accessToken ?: error("Access token not set")
		return "$baseUrl$path?userId=$userId&api_key=$token"
	}
}

/** The plugin's channel ids have no dashes. */
fun catchUpKey(id: String): String = id.replace("-", "").lowercase()

/** The answer as a lookup: channels with no days (or 0) can't replay. */
fun catchUpChannelMap(answer: CatchUpChannels): Map<String, Int> =
	answer.channels.filter { it.itemId.isNotBlank() && it.days > 0 }
		.associate { catchUpKey(it.itemId) to it.days }

@Serializable
data class CatchUpChannels(val channels: List<CatchUpChannel> = emptyList())

@Serializable
data class CatchUpChannel(
	@SerialName("item_id") val itemId: String = "",
	val key: String? = null,
	val days: Int = 0,
)

@Serializable
data class CatchUpProgrammes(
	val days: Int = 0,
	val oldest: Long? = null,
	val programmes: List<CatchUpProgramme> = emptyList(),
)

@Serializable
data class CatchUpProgramme(
	val title: String = "",
	@SerialName("sub_title") val subTitle: String? = null,
	val description: String? = null,
	val category: String? = null,
	val start: Long = 0,
	val end: Long = 0,
	val now: Boolean = false,
	val partial: Boolean = false,
)

@Serializable
data class CatchUpStartBody(
	@SerialName("item_id") val itemId: String,
	val start: Long,
	val end: Long,
	val title: String,
)

@Serializable
data class CatchUpReplay(
	val id: String,
	val start: Long = 0,
	val end: Long = 0,
	val oldest: Long? = null,
	val at: Long? = null,
	val title: String? = null,
	// The server's channel name or details: not needed here, any shape
	val channel: kotlinx.serialization.json.JsonElement? = null,
)

/** A replay, or why not ([error] is the server's own sentence, null when it gave none). */
data class CatchUpAnswer(
	val replay: CatchUpReplay? = null,
	val error: String? = null,
	val status: Int = 0,
	val unreachable: Boolean = false,
)
