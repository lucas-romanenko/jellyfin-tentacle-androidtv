package org.jellyfin.androidtv.ui.playback

import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo

/*
 * A recording Jellyfin is still writing, played from its start (#239).
 *
 * While it records, Jellyfin swaps the item's own media source for one of its own (another id,
 * File, infinite, no runtime), offered only as HLS: `live.m3u8`, an EVENT playlist that ffmpeg
 * remuxes from 0:00 of the growing .ts (stream copy, as fast as the disk reads) and keeps
 * appending to until the recording stops. So the player can seek anywhere in the part already
 * remuxed, and the stream doesn't end while it records. It is a second reader of the file only:
 * no new provider connection.
 *
 * Three things differ from a finished recording:
 * - PlaybackInfo must not name the item's own media source: that id isn't offered while it
 *   records, and Jellyfin answered NoCompatibleStream (what #229 saw).
 * - The playlist always starts at 0:00 and the player seeks itself. The stream URL names a
 *   start only so the remux reads fast (#253, [growingStreamUrl]).
 * - Jellyfin has no runtime for the item, and treats any position it is told on an item without
 *   a runtime as "watched to the end": the first progress report marked the recording watched and
 *   set its position to 0 (checked on 10.11.8). So the reports leave the position out, the stop
 *   is reported as failed (Jellyfin then leaves the user data alone), and the position is saved
 *   on its own ([growingStopPosition]).
 */

/** Jellyfin's status of a recording being written ([BaseItemDto.status]). */
private const val STATUS_IN_PROGRESS = "InProgress"

/** How far from the end of what's written a seek may land, so the player has segments to play. */
const val GROWING_EDGE_MARGIN_MS = 10_000L

/**
 * How long a resume (or Watch live) waits for the server's remux to reach the position when it
 * comes on slowly or not at all, and how long at most while it is catching up fast
 * ([GrowingCatchUp]).
 */
const val GROWING_RESUME_WAIT_MS = 45_000L
const val GROWING_CATCH_UP_MAX_MS = 180_000L

/**
 * Where the remux starts, wherever the player does: past the end of any recording, so all of it is
 * read fast and the whole timeline is there soon (at 10x there were 5 min of it after half a
 * minute, this way all 75 min of the test clip within 20 s). How long the recording is can't be
 * told from the item: its start is the programme's, without the pre-padding. Under 24 h: Jellyfin
 * writes it as hh:mm:ss.
 */
const val GROWING_LIVE_REMUX_START_MS = 23 * 3_600_000L

/**
 * The start position that asks for the live end of a recording still recording (Watch live,
 * Lucas 30 Oct: one player, cable-box style). No recording is 24 days long.
 */
const val GROWING_LIVE_EDGE_MS: Long = 2_147_483_647L

fun isLiveEdgeStart(positionMs: Long): Boolean = positionMs >= GROWING_LIVE_EDGE_MS

/**
 * Whether the server's remux has caught up with the recording: what's written grew no faster
 * than 2.5x real time over [overMs]. While it catches up with a long recording it grows minutes
 * per second; once caught up, a segment (3 s) every 3 s.
 */
fun growingCaughtUp(grewMs: Long, overMs: Long): Boolean = overMs > 0 && grewMs * 2 < overMs * 5

/**
 * How the server's remux of a growing recording comes on, from the length the player sees (it
 * changes with every playlist update). A 150 min game took 55 s to read (9 GB, about 3 min of
 * video a second), so a wait that ends after 45 s whatever happens put Watch live at 2:10 of a
 * longer one.
 */
class GrowingCatchUp(private val askedAtMs: Long) {
	private var writtenMs = -1L
	private var changedAtMs = 0L
	private var grewMs = -1L
	private var overMs = -1L

	fun update(writtenMs: Long, nowMs: Long) {
		if (writtenMs == this.writtenMs) return
		if (this.writtenMs > 0) {
			grewMs = writtenMs - this.writtenMs
			overMs = nowMs - changedAtMs
		}
		this.writtenMs = writtenMs
		changedAtMs = nowMs
	}

	/** The remux is at the recording's live end: its last growth was about real time. */
	val atLiveEnd: Boolean get() = grewMs >= 0 && growingCaughtUp(grewMs, overMs)

	/**
	 * Waited long enough: [GROWING_RESUME_WAIT_MS], or [GROWING_CATCH_UP_MAX_MS] while it still
	 * grows at 20x real time or faster (a remux read at 10x would take many minutes).
	 */
	fun givenUp(nowMs: Long): Boolean {
		val waitedMs = nowMs - askedAtMs
		if (waitedMs < GROWING_RESUME_WAIT_MS) return false
		val sinceMs = maxOf(overMs, nowMs - changedAtMs)
		return waitedMs >= GROWING_CATCH_UP_MAX_MS || grewMs < 0 || grewMs < sinceMs * 20
	}
}

/** A recording that is still recording, by the item alone (before any PlaybackInfo). */
fun isRecordingInProgress(item: BaseItemDto?): Boolean =
	item != null && item.type == BaseItemKind.RECORDING && item.status == STATUS_IN_PROGRESS

/**
 * The source Jellyfin offers for a recording still being written: a local file, infinite, not a
 * tuner's live stream. A live channel is infinite too but always has a live stream id.
 */
fun isGrowingRecordingSource(itemType: BaseItemKind?, source: MediaSourceInfo?): Boolean =
	source != null && itemType != BaseItemKind.TV_CHANNEL &&
		source.isInfiniteStream && source.liveStreamId.isNullOrEmpty() && source.protocol == MediaProtocol.FILE

/** The item's media source id to ask PlaybackInfo for: none while it records (see above). */
fun playbackMediaSourceId(item: BaseItemDto?, sourceId: String?): String? =
	if (isRecordingInProgress(item)) null else sourceId

/**
 * Where a seek in a growing recording lands: never past what's written (less a margin), so
 * seeking or skipping to the end plays the latest part instead of ending the recording.
 * [writtenMs] 0 or less is unknown: the seek is left as asked. [liveEdgeMs] is the player's own
 * live position for the playlist (Media3: three segment durations back, the HLS rule), used when
 * it is further back than the margin. Jellyfin's playlist can say segments are 16 s long (one
 * long segment early in a game, 31 Oct): 10 s from the end then ran dry before the next playlist
 * refresh and stalled at the edge.
 */
fun growingSeekTarget(requestedMs: Long, writtenMs: Long, liveEdgeMs: Long = -1): Long {
	if (requestedMs <= 0) return 0
	if (writtenMs <= 0) return requestedMs
	var end = writtenMs - GROWING_EDGE_MARGIN_MS
	if (liveEdgeMs in 1 until end) end = liveEdgeMs
	return requestedMs.coerceAtMost(end.coerceAtLeast(0))
}

/**
 * Whether a resume at [targetMs] can seek now: the server's remux has reached it, or the wait is
 * over ([GrowingCatchUp.givenUp]; then the seek goes as far as there is).
 */
fun growingResumeReady(targetMs: Long, writtenMs: Long, givenUp: Boolean): Boolean =
	writtenMs >= targetMs + GROWING_EDGE_MARGIN_MS || givenUp

/**
 * Where a growing recording that is still on its way there (Watch live, a resume) goes on when its
 * stream has to be opened again, or -1 when it is there already. Until it arrives the player's own
 * position is only where it plays meanwhile (0:00 for Watch live, the first seconds for a resume).
 */
fun growingTargetMs(goingLive: Boolean, seekPendingMs: Long): Long = when {
	goingLive -> GROWING_LIVE_EDGE_MS
	seekPendingMs > 0 -> seekPendingMs
	else -> -1L
}

/**
 * Whether a growing recording is still on its way to where it was asked to play: live, or a
 * position ([seekPendingMs], or [startMs] before its first picture). What the player plays
 * meanwhile, the first minutes, is neither shown nor heard.
 */
fun growingWaits(growing: Boolean, goingLive: Boolean, seekPendingMs: Long, startMs: Long): Boolean =
	growing && (goingLive || seekPendingMs > 0 || startMs > 0)

/**
 * The position (ms) to save for a growing recording when playback stops. Under a minute in is
 * "not started" (0), as Jellyfin's own resume threshold. The end of the stream after the
 * recording finished is reported as a normal stop instead, which marks it watched.
 */
fun growingStopPosition(positionMs: Long): Long = if (positionMs >= 60_000L) positionMs else 0L

/** What to do when the stream of a growing recording ended ([growingAfterEnd]). */
enum class GrowingEnd { OPEN_AGAIN, CLOSE, FINISHED }

/** Reopens in a row, and how long after the last one an end counts as a new one. */
const val GROWING_RESTARTS = 3
const val GROWING_RESTARTS_FORGET_MS = 300_000L

/**
 * The stream ended after [restarts] reopens in a row. Only a recording that no longer records is
 * finished (a normal stop, which marks it watched). One that still records is opened again; when
 * that didn't help [GROWING_RESTARTS] times in a row the player closes and keeps the position.
 */
fun growingAfterEnd(stillRecording: Boolean, restarts: Int): GrowingEnd = when {
	!stillRecording -> GrowingEnd.FINISHED
	restarts < GROWING_RESTARTS -> GrowingEnd.OPEN_AGAIN
	else -> GrowingEnd.CLOSE
}

/** The reopens that still count [sinceMs] after the last one: a long game may break off often. */
fun growingRestartsNow(restarts: Int, sinceMs: Long): Int = if (sinceMs > GROWING_RESTARTS_FORGET_MS) 0 else restarts

/*
 * Where the server's remux starts reading fast (#253). Jellyfin reads the growing file through
 * its own stream (LiveTv/LiveRecordings/{id}/stream), which can't seek, so `StartTimeTicks` (an
 * input `-ss`) can't skip anything: ffmpeg logs "could not seek to position" and, with stream
 * copy, still writes the whole recording from 0:00 into the playlist, so positions stay the
 * recording's own. What it does change is `-readrate 10`: the part before the start is read at
 * disk speed and only the part after it at 10x. Checked with Jellyfin's own ffmpeg (7.1.3) and its
 * remux arguments on a 10 min file: 8 min in was reached in about 1 s instead of 48 s. Without
 * it a reopen at 24:30 took minutes to get back there (the viewer saw the timeline start over),
 * and Watch live on a 4 h recording ~27 min. An ffmpeg that throttles the skipped part too is
 * as slow as before, never slower.
 *
 * Only for Jellyfin's HLS remux (a progressive URL, or a server whose input can seek, such as
 * Emby, would really start there and shift every position), and only when every stream is
 * copied: a stream ffmpeg encodes (audio it converts, video it transcodes, a subtitle burnt in)
 * loses everything before the start, so that part would play silent or not at all (checked:
 * audio encoded after a failed `-ss` was missing until the start). Copy is judged from the URL
 * the way Jellyfin decides it: the source's codecs in its `VideoCodec`/`AudioCodec` lists, no
 * stream copy turned off, no subtitle burnt in, and no transcode reason but the container's.
 */

/** Transcode reasons that keep every stream copied (only the container changes). */
private val GROWING_COPY_REASONS = setOf("ContainerNotSupported", "DirectPlayError")

private fun queryParams(url: String): List<Pair<String, String>> =
	url.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.map {
		it.substringBefore('=') to try {
			java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
		} catch (e: IllegalArgumentException) {
			"\u0000" // undecodable: matches no codec or reason, so no fast start
		}
	}

private fun List<Pair<String, String>>.param(name: String): String? =
	firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

/**
 * The growing recording's stream URL with the remux start in it, or [url] as it is when the start
 * can't be used safely (see above). Jellyfin leaves the start out of HLS URLs (it seeks by segment
 * there), but its master playlist passes its query on to `live.m3u8`, which gives it to ffmpeg.
 * [videoCodec] is the source's video codec, [audioCodecs] its audio codecs by stream index.
 */
fun growingStreamUrl(
	url: String,
	remuxStartMs: Long,
	videoCodec: String?,
	audioCodecs: Map<Int, String>,
	defaultAudioIndex: Int?,
	isEmby: Boolean, // or a server it can't tell: only Jellyfin gets the start
): String {
	if (remuxStartMs <= 0 || isEmby || !url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) return url
	if (!growingCopiesEveryStream(url, videoCodec, audioCodecs, defaultAudioIndex)) return url
	val q = url.indexOf('?')
	val base = if (q < 0) url else url.substring(0, q)
	val params = if (q < 0) mutableListOf() else url.substring(q + 1).split('&')
		.filter { it.isNotEmpty() && !it.substringBefore('=').equals("StartTimeTicks", ignoreCase = true) }
		.toMutableList()
	params.add("StartTimeTicks=${remuxStartMs * 10_000}")
	return base + "?" + params.joinToString("&")
}

/** Whether Jellyfin will copy every stream for this URL (see above). */
fun growingCopiesEveryStream(url: String, videoCodec: String?, audioCodecs: Map<Int, String>, defaultAudioIndex: Int?): Boolean {
	val params = queryParams(url)
	fun list(name: String) = params.param(name)?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }.orEmpty()
	if (!list("TranscodeReasons").all { reason -> GROWING_COPY_REASONS.any { it.equals(reason, ignoreCase = true) } }) return false
	if (params.param("AllowVideoStreamCopy").equals("false", true) || params.param("AllowAudioStreamCopy").equals("false", true)) return false
	if (params.param("SubtitleMethod").equals("Encode", true)) return false
	if (videoCodec.isNullOrBlank() || videoCodec.lowercase() !in list("VideoCodec")) return false
	val audioIndex = params.param("AudioStreamIndex")?.toIntOrNull() ?: defaultAudioIndex ?: audioCodecs.keys.minOrNull()
	val audioCodec = audioIndex?.let { audioCodecs[it] } ?: return audioCodecs.isEmpty()
	return audioCodec.lowercase() in list("AudioCodec")
}

/*
 * The plugin's byte-range list of the growing file (#253, server #929): Tentacle's
 * `GET /Tentacle/Recordings/{id}/growing.m3u8`, an HLS EVENT playlist of ~6 s `#EXT-X-BYTERANGE`
 * segments of the recording's own .ts (`#EXT-X-DISCONTINUITY` where the provider's clock steps,
 * `#EXT-X-ENDLIST` once it stopped recording). No remux: the whole recorded part is on the
 * timeline at once, seeks need no catch-up wait, and Watch live is the player's own live position.
 * 404 (not recording, or a plugin without it) and anything unreadable keep Jellyfin's remux above.
 *
 * The list is the file as it is, every stream as recorded: the app uses it only where Jellyfin's
 * remux would copy every stream for this TV ([growingCopiesEveryStream]), so the TV plays nothing
 * it wouldn't play today. A track the person picked that isn't the default keeps the remux (the
 * list carries all tracks and the player picks its own default).
 */

/** The plugin's line for a list that holds everything written so far. */
private const val GROWING_LIST_CAUGHT_UP = "#EXT-X-TENTACLE-CAUGHT-UP"

/**
 * How long Watch live or a resume waits for a list the plugin is still reading in (it started
 * mid-recording: a cold 6 GB file took about a minute) before it plays what there is.
 */
const val GROWING_LIST_WAIT_MS = 60_000L

/** The list's URL on [baseUrl] (the item's own server) with the person's own token. */
fun growingListUrl(baseUrl: String, itemId: java.util.UUID, token: String): String =
	baseUrl.trimEnd('/') + "/Tentacle/Recordings/" + itemId.toString().replace("-", "") +
		"/growing.m3u8?ApiKey=" + java.net.URLEncoder.encode(token, "UTF-8")

/** What the plugin's list says, or null for a body that isn't one. */
data class GrowingList(val segments: Int, val caughtUp: Boolean, val ended: Boolean, val durationMs: Long = 0)

fun parseGrowingList(body: String?): GrowingList? {
	if (body == null || !body.trimStart().startsWith("#EXTM3U")) return null
	val lines = body.lineSequence().map { it.trim() }.toList()
	return GrowingList(
		segments = lines.count { it.startsWith("#EXTINF") },
		caughtUp = lines.any { it == GROWING_LIST_CAUGHT_UP },
		ended = lines.any { it == "#EXT-X-ENDLIST" },
		durationMs = lines.filter { it.startsWith("#EXTINF:") }
			.sumOf { Math.round((it.removePrefix("#EXTINF:").substringBefore(',').trim().toDoubleOrNull() ?: 0.0) * 1000) },
	)
}

/**
 * Whether a start (Watch live, a resume at [startMs]) waits for the list to hold everything
 * written so far: otherwise its end isn't live and a resume may lie past it. From the start never
 * waits, and nothing waits past [GROWING_LIST_WAIT_MS].
 */
fun growingListWaits(list: GrowingList, live: Boolean, startMs: Long, waitedMs: Long): Boolean =
	(live || startMs > 0) && !list.caughtUp && !list.ended && waitedMs < GROWING_LIST_WAIT_MS

/** Whether to play the list (if the plugin has one) instead of Jellyfin's remux (see above). */
fun growingListUsable(
	remuxUrl: String?,
	videoCodec: String?,
	audioCodecs: Map<Int, String>,
	defaultAudioIndex: Int?,
	pickedAudioIndex: Int?,
	isEmby: Boolean,
	failedBefore: Boolean,
): Boolean {
	if (remuxUrl == null || isEmby || failedBefore) return false
	if (pickedAudioIndex != null && pickedAudioIndex != (defaultAudioIndex ?: audioCodecs.keys.minOrNull())) return false
	return growingCopiesEveryStream(remuxUrl, videoCodec, audioCodecs, defaultAudioIndex)
}

/**
 * Where the player starts in a list of [listMs] (what the list held when it was read): Watch live
 * just behind its end ([growingSeekTarget], as Jellyfin Web does: the list's own start is 0:00,
 * which Media3 takes for its default position), from the start at 1 ms (0 is "the default
 * position" to Media3), a resume at its position, never past what's written.
 */
fun growingListStartMs(live: Boolean, positionMs: Long, listMs: Long): Long = when {
	live -> growingSeekTarget(Long.MAX_VALUE, listMs).let { if (it == Long.MAX_VALUE) 1L else it }
	positionMs <= 0 -> 1L
	else -> growingSeekTarget(positionMs, listMs)
}.coerceAtLeast(1L)
