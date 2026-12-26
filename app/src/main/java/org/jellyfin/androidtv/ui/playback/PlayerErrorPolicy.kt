@file:JvmName("PlayerErrorPolicy")

package org.jellyfin.androidtv.ui.playback

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException

/** A live stream that shows no progress this long, once it has played, is retried (#60). */
const val LIVE_STALL_MS = 20_000L

/** The same before the first frame: opening a tuner and starting its remux can take a while. */
const val LIVE_START_STALL_MS = 30_000L

/**
 * Whether a film or episode that the player says has ended stopped well before its end (a
 * transcode or a provider stream that died). The player only sees end of stream, so this used
 * to count as watched and start the next episode a few minutes in. Credits and a runtime that
 * is a little off stay a normal end: the margin is a minute, or 5 % of the runtime if longer.
 * Unknown runtime (0 or less) is never early.
 */
fun endedEarly(isLive: Boolean, positionMs: Long, runtimeMs: Long): Boolean =
	!isLive && runtimeMs > 0 && positionMs >= 0 && positionMs < runtimeMs - maxOf(60_000L, runtimeMs / 20)

/**
 * Whether a live TV error can be retried by preparing the same stream again, before asking the
 * server for a new one (#19). Asking again opens another consumer on the tuner, kills the
 * running transcode and can cost an upstream connection. Network errors, a 5xx on a segment and
 * falling behind the live window are worth one in-place retry; a decoder or format error isn't.
 */
fun canReprepareLiveInPlace(errorCode: Int, httpStatus: Int?): Boolean = when (errorCode) {
	PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
	PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
	PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
	PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> true
	PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> httpStatus == null || httpStatus >= 500
	else -> false
}

/** How many times a server stream that hasn't sent its first segment is waited for in place (H1). */
const val SERVER_START_WAITS = 4

/**
 * Whether a server stream (remux or transcode) that timed out before its first frame is prepared
 * again as it is, instead of asking the server for a new one (H1, audit 2026-10-19). The server
 * may still be preparing it: extracting a subtitle from a remote file took minutes, and every
 * retry started another encode of the same title, three at once in the end. The same URL joins
 * the encode the server is already preparing.
 */
fun canWaitForServerStart(isLive: Boolean, serverStream: Boolean, hasPlayed: Boolean, waits: Int, errorCode: Int): Boolean =
	!isLive && serverStream && !hasPlayed && waits < SERVER_START_WAITS && when (errorCode) {
		PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
		PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> true
		else -> false
	}

/** A film whose server doesn't answer is asked for again this often, for about a minute and a half. */
const val PLAYBACK_INFO_RETRY_MS = 5_000L
const val PLAYBACK_INFO_RETRIES = 18

/**
 * Whether a film's stream is asked for again after the server failed to answer: it is restarting
 * (no connection, a 502-504) or the network is away for a moment. Any other status, or an answer
 * that names a reason, is about this title: said at once.
 */
fun canAskPlaybackInfoAgain(error: Exception, retries: Int): Boolean = retries < PLAYBACK_INFO_RETRIES && isServerNotAnswering(error)

/** No answer from the server itself, as opposed to an answer that refuses this title. */
fun isServerNotAnswering(error: Exception?): Boolean = when (error) {
	is org.jellyfin.androidtv.data.compat.PlaybackException -> false
	is InvalidStatusException -> error.status in 502..504
	is ApiClientException -> true
	else -> false
}

/** What the player says while it waits for the server ([canWaitForServerStart]). */
enum class StartWaitMessage { SUBTITLES, STREAM, STILL }

fun startWaitMessage(waitsBefore: Int, burningSubtitles: Boolean): StartWaitMessage = when {
	waitsBefore > 0 -> StartWaitMessage.STILL
	burningSubtitles -> StartWaitMessage.SUBTITLES
	else -> StartWaitMessage.STREAM
}

/** The HTTP status behind a player error, if the server answered one. */
@OptIn(UnstableApi::class)
fun playerErrorHttpStatus(error: PlaybackException?): Int? =
	(error?.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode

/**
 * The `detail` of a JSON error body, the way Tentacle explains a refused request
 * (`{"detail": "<channel> is not streaming right now"}`); null for anything else (#44).
 */
fun serverErrorDetail(body: ByteArray?): String? {
	if (body == null || body.isEmpty()) return null
	return try {
		Json.parseToJsonElement(body.decodeToString()).jsonObject["detail"]?.jsonPrimitive?.contentOrNull
			?.trim()?.takeIf { it.isNotEmpty() && it.length <= 300 }
	} catch (_: Exception) {
		null
	}
}

/** The server's explanation of a failed request for a player error, if it sent one. */
@OptIn(UnstableApi::class)
fun playerErrorDetail(error: PlaybackException?): String? =
	serverErrorDetail((error?.cause as? HttpDataSource.InvalidResponseCodeException)?.responseBody)

/**
 * One line that says what failed (#19, #24): the error's name, the HTTP status and the request
 * path. Never the query, which carries the access token.
 */
@OptIn(UnstableApi::class)
fun describePlayerError(error: PlaybackException): String = buildString {
	append(error.errorCodeName)
	when (val cause = error.cause) {
		is HttpDataSource.InvalidResponseCodeException -> append(" HTTP ${cause.responseCode} ${cause.dataSpec.uri.path}")
		is HttpDataSource.HttpDataSourceException -> append(" ${cause.javaClass.simpleName} ${cause.dataSpec.uri.path}")
		null -> Unit
		else -> append(" ${cause.javaClass.simpleName}")
	}
}
