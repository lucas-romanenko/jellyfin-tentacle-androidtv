package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import java.util.UUID

/**
 * A recording still recording, played from its start (#239). What Jellyfin 10.11.8 answered for
 * one (throwaway server, 30 Oct): the item's own source id while it records gives
 * NoCompatibleStream; without it, a File source, infinite, no live stream id, HLS only.
 */
class GrowingRecordingTests : FunSpec({
	fun source(infinite: Boolean, liveStreamId: String? = null, protocol: MediaProtocol = MediaProtocol.FILE) = MediaSourceInfo(
		protocol = protocol, type = MediaSourceType.DEFAULT, isRemote = false, readAtNativeFramerate = false,
		ignoreDts = true, ignoreIndex = true, genPtsInput = false, supportsTranscoding = true,
		supportsDirectStream = false, supportsDirectPlay = false, isInfiniteStream = infinite,
		requiresOpening = false, requiresClosing = false, requiresLooping = false, supportsProbing = true,
		transcodingSubProtocol = MediaStreamProtocol.HLS, hasSegments = false, liveStreamId = liveStreamId,
	)
	fun recording(status: String?) = BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.RECORDING, status = status)

	test("a recording is in progress by Jellyfin's status") {
		isRecordingInProgress(recording("InProgress")) shouldBe true
		isRecordingInProgress(recording("Completed")) shouldBe false
		isRecordingInProgress(recording(null)) shouldBe false
		isRecordingInProgress(BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.MOVIE, status = "InProgress")) shouldBe false
		isRecordingInProgress(null) shouldBe false
	}

	test("PlaybackInfo names no media source while it records (its own id gives NoCompatibleStream)") {
		playbackMediaSourceId(recording("InProgress"), "abc") shouldBe null
		playbackMediaSourceId(recording("Completed"), "abc") shouldBe "abc"
		playbackMediaSourceId(BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.MOVIE), "abc") shouldBe "abc"
	}

	test("the growing file's source: File, infinite, no live stream") {
		isGrowingRecordingSource(BaseItemKind.RECORDING, source(infinite = true)) shouldBe true
	}

	test("a live channel, a finished recording and a remote stream are not") {
		isGrowingRecordingSource(BaseItemKind.TV_CHANNEL, source(infinite = true, liveStreamId = "x")) shouldBe false
		isGrowingRecordingSource(BaseItemKind.RECORDING, source(infinite = true, liveStreamId = "x")) shouldBe false
		isGrowingRecordingSource(BaseItemKind.RECORDING, source(infinite = false)) shouldBe false
		isGrowingRecordingSource(BaseItemKind.MOVIE, source(infinite = true, protocol = MediaProtocol.HTTP)) shouldBe false
		isGrowingRecordingSource(BaseItemKind.RECORDING, null) shouldBe false
	}

	test("a seek stays within what's written, short of its end") {
		growingSeekTarget(60_000, 3_600_000) shouldBe 60_000
		growingSeekTarget(3_600_000, 3_600_000) shouldBe 3_590_000
		growingSeekTarget(9_000_000, 3_600_000) shouldBe 3_590_000
		growingSeekTarget(-5, 3_600_000) shouldBe 0
		growingSeekTarget(5_000, 4_000) shouldBe 0
		growingSeekTarget(60_000, 0) shouldBe 60_000
	}

	test("live is the player's own live position when that is further back (16 s segments, 31 Oct)") {
		growingSeekTarget(GROWING_LIVE_EDGE_MS, writtenMs = 5_227_200, liveEdgeMs = 5_179_200) shouldBe 5_179_200
		growingSeekTarget(GROWING_LIVE_EDGE_MS, writtenMs = 3_600_000, liveEdgeMs = 3_595_000) shouldBe 3_590_000
		growingSeekTarget(60_000, writtenMs = 3_600_000, liveEdgeMs = 3_550_000) shouldBe 60_000
		growingSeekTarget(GROWING_LIVE_EDGE_MS, writtenMs = 3_600_000, liveEdgeMs = -1) shouldBe 3_590_000
	}

	test("a resume waits for the server's remux to reach it, or until the wait is over") {
		growingResumeReady(targetMs = 1_800_000, writtenMs = 600_000, givenUp = false) shouldBe false
		growingResumeReady(targetMs = 1_800_000, writtenMs = 1_810_000, givenUp = false) shouldBe true
		growingResumeReady(targetMs = 1_800_000, writtenMs = 600_000, givenUp = true) shouldBe true
	}

	test("Watch live asks for the live end with a position no recording reaches") {
		isLiveEdgeStart(GROWING_LIVE_EDGE_MS) shouldBe true
		isLiveEdgeStart(Int.MAX_VALUE.toLong()) shouldBe true
		isLiveEdgeStart(4 * 3_600_000L) shouldBe false
		isLiveEdgeStart(0) shouldBe false
		growingSeekTarget(GROWING_LIVE_EDGE_MS, 3_600_000) shouldBe 3_590_000
	}

	test("the remux has caught up once it grows at about real time") {
		growingCaughtUp(grewMs = 600_000, overMs = 5_000) shouldBe false
		growingCaughtUp(grewMs = 6_000, overMs = 5_000) shouldBe true
		growingCaughtUp(grewMs = 0, overMs = 5_000) shouldBe true
		growingCaughtUp(grewMs = 12_500, overMs = 5_000) shouldBe false
		growingCaughtUp(grewMs = 3_000, overMs = 0) shouldBe false
	}

	/** Plays a remux to the app: the length after each playlist update; when the wait ends, and where. */
	fun watchLive(everyMs: Long, writtenAt: (Long) -> Long): Pair<Long, Long> {
		val catchUp = GrowingCatchUp(askedAtMs = 0)
		var written = -1L
		for (now in 0L..600_000L step 300) {
			if (now % everyMs == 0L) written = writtenAt(now)
			catchUp.update(written, now)
			if (catchUp.atLiveEnd || catchUp.givenUp(now)) return now to written
		}
		error("never ended")
	}

	test("Watch live waits until the remux is at the live end, however long the recording") {
		// Measured with Jellyfin's ffmpeg: about 175 s of video a second
		for (minutes in listOf(5, 35, 105, 180, 300)) {
			val (waited, landed) = watchLive(everyMs = 3_000) { now -> minOf(now * 175 + 2_000, minutes * 60_000L + now) }
			(minutes * 60_000L + waited - landed <= 3_000) shouldBe true
		}
	}

	test("Watch live does not stop before the live end because of the pre-padding") {
		// 90 min into the programme, recorded from 15 min before it: 105 min in the file
		val (_, landed) = watchLive(everyMs = 3_000) { now -> minOf(now * 175 + 2_000, 105 * 60_000L + now) }
		(landed >= 105 * 60_000L) shouldBe true
	}

	test("a remux that comes on slowly, stands still or never starts is waited for 45 s, a fast one 3 min") {
		watchLive(everyMs = 3_000) { now -> now * 10 + 2_000 }.first shouldBe 45_000 // -readrate 10
		watchLive(everyMs = 3_000) { 600_000 }.first shouldBe 45_000
		watchLive(everyMs = 3_000) { 0 }.first shouldBe 45_000
		watchLive(everyMs = 3_000) { now -> now * 30 + 2_000 }.first shouldBe 180_000
		// Fast at first, then nothing more: half a minute later it is over
		val (stopped, _) = watchLive(everyMs = 3_000) { now -> minOf(now, 42_000L) * 175 + 2_000 }
		(stopped in 45_000L..75_000L) shouldBe true
	}

	test("a stream opened again goes on to where it was still going, else to where it plays (-1)") {
		growingTargetMs(goingLive = true, seekPendingMs = -1) shouldBe GROWING_LIVE_EDGE_MS
		growingTargetMs(goingLive = false, seekPendingMs = 6_300_000) shouldBe 6_300_000
		growingTargetMs(goingLive = false, seekPendingMs = -1) shouldBe -1
	}

	test("on its way to live or to a position, the first minutes it plays meanwhile are not shown") {
		growingWaits(growing = true, goingLive = true, seekPendingMs = -1, startMs = 0) shouldBe true // Watch live
		growingWaits(growing = true, goingLive = false, seekPendingMs = -1, startMs = 6_300_000) shouldBe true // Resume, no picture yet
		growingWaits(growing = true, goingLive = false, seekPendingMs = 6_300_000, startMs = 0) shouldBe true
		growingWaits(growing = true, goingLive = false, seekPendingMs = -1, startMs = 0) shouldBe false // Play from start, or arrived
		growingWaits(growing = false, goingLive = true, seekPendingMs = -1, startMs = 6_300_000) shouldBe false // finished meanwhile
	}

	test("the position saved at a stop: under a minute is not started") {
		growingStopPosition(30_000) shouldBe 0
		growingStopPosition(0) shouldBe 0
		growingStopPosition(754_000) shouldBe 754_000
	}

	test("a stream that ends while it still records is opened again, never taken for the end of the recording") {
		growingAfterEnd(stillRecording = true, restarts = 0) shouldBe GrowingEnd.OPEN_AGAIN
		growingAfterEnd(stillRecording = true, restarts = 2) shouldBe GrowingEnd.OPEN_AGAIN
		growingAfterEnd(stillRecording = true, restarts = 3) shouldBe GrowingEnd.CLOSE
		growingAfterEnd(stillRecording = false, restarts = 0) shouldBe GrowingEnd.FINISHED
		growingAfterEnd(stillRecording = false, restarts = 3) shouldBe GrowingEnd.FINISHED
	}

	test("only reopens in a row count: a long game may break off more than three times") {
		growingRestartsNow(restarts = 3, sinceMs = 60_000) shouldBe 3
		growingRestartsNow(restarts = 3, sinceMs = 1_800_000) shouldBe 0
	}

	test("the remux is asked to start past any recording, so all of it is read at disk speed (#253)") {
		// Jellyfin writes it as hh:mm:ss (24 h would be 0:00)
		(GROWING_LIVE_REMUX_START_MS in 20 * 3_600_000L until 24 * 3_600_000L) shouldBe true
	}

	val hls = "https://jf.example/videos/abc/master.m3u8?DeviceId=d&VideoCodec=h264,hevc&AudioCodec=aac,mp3&TranscodeReasons=ContainerNotSupported"
	val aac = mapOf(1 to "aac")
	fun url(u: String, ms: Long, video: String? = "h264", audio: Map<Int, String> = aac, default: Int? = 1, emby: Boolean = false) =
		growingStreamUrl(u, ms, video, audio, default, emby)

	test("the start goes into the stream URL, which Jellyfin leaves it out of for HLS (#253)") {
		url(hls, 1_470_000) shouldBe "$hls&StartTimeTicks=14700000000"
		url(hls, 0) shouldBe hls
		url("$hls&StartTimeTicks=5", 2_000) shouldBe "$hls&StartTimeTicks=20000000"
		url("https://jf.example/videos/abc/live.m3u8?VideoCodec=h264&AudioCodec=aac", 2_000) shouldBe
			"https://jf.example/videos/abc/live.m3u8?VideoCodec=h264&AudioCodec=aac&StartTimeTicks=20000000"
	}

	test("only Jellyfin's HLS remux gets it: elsewhere the server could really start there (#253)") {
		url(hls, 60_000, emby = true) shouldBe hls
		val progressive = "https://jf.example/videos/abc/stream.ts?VideoCodec=h264&AudioCodec=aac"
		url(progressive, 60_000) shouldBe progressive
	}

	test("the start is left out when Jellyfin would encode a stream: the part before it would be silent (#253)") {
		// MP2 broadcast audio the TV's profile doesn't list: encoded, though the reasons say only container
		url(hls, 60_000, audio = mapOf(1 to "mp2")) shouldBe hls
		// The audio picked, not the default
		url("$hls&AudioStreamIndex=2", 60_000, audio = mapOf(1 to "aac", 2 to "ac3")) shouldBe "$hls&AudioStreamIndex=2"
		// The forced H.264 retry on an HEVC source
		val h264Only = hls.replace("h264,hevc", "h264")
		url(h264Only, 60_000, video = "hevc") shouldBe h264Only
		url(hls, 60_000, video = null) shouldBe hls
		for (extra in listOf("&TranscodeReasons=AudioCodecNotSupported", "&AllowAudioStreamCopy=false", "&SubtitleMethod=Encode")) {
			val u = hls.replace("&TranscodeReasons=ContainerNotSupported", "") + extra
			url(u, 60_000) shouldBe u
		}
		url(hls.replace("ContainerNotSupported", "ContainerNotSupported%2CVideoLevelNotSupported"), 60_000) shouldBe
			hls.replace("ContainerNotSupported", "ContainerNotSupported%2CVideoLevelNotSupported")
		// No audio at all is fine
		url(hls, 60_000, audio = emptyMap(), default = null) shouldBe "$hls&StartTimeTicks=600000000"
	}
	test("an unknown audio codec or a malformed URL means no fast start, never a crash (#253)") {
		url(hls, 60_000, audio = mapOf(1 to "")) shouldBe hls
		val bad = "https://jf.example/videos/abc/master.m3u8?VideoCodec=h264&AudioCodec=aac&TranscodeReasons=%E0%A4%A"
		url(bad, 60_000) shouldBe bad
	}

	test("the plugin's list URL: the item's server, the id, the person's token (#253)") {
		val id = UUID.fromString("0a1b2c3d-0000-1111-2222-333344445555")
		growingListUrl("https://jf.example/", id, "t k+/") shouldBe
			"https://jf.example/Tentacle/Recordings/0a1b2c3d000011112222333344445555/growing.m3u8?ApiKey=t+k%2B%2F"
		growingListUrl("http://10.0.0.2:8096", id, "abc") shouldBe
			"http://10.0.0.2:8096/Tentacle/Recordings/0a1b2c3d000011112222333344445555/growing.m3u8?ApiKey=abc"
	}

	test("the list says how many segments it has, whether it caught up and whether it ended (#253)") {
		val head = "#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-PLAYLIST-TYPE:EVENT\n#EXT-X-START:TIME-OFFSET=0\n"
		val seg = "#EXTINF:6.0,\n#EXT-X-BYTERANGE:100@0\ngrowing.ts?ApiKey=x\n"
		parseGrowingList(head + seg + seg) shouldBe GrowingList(segments = 2, caughtUp = false, ended = false, durationMs = 12_000)
		parseGrowingList(head + seg + "#EXT-X-TENTACLE-CAUGHT-UP\n") shouldBe GrowingList(1, caughtUp = true, ended = false, durationMs = 6_000)
		parseGrowingList(head + seg + "#EXT-X-DISCONTINUITY\n#EXTINF:5.96,\ngrowing.ts\n#EXT-X-ENDLIST\r\n") shouldBe
			GrowingList(2, caughtUp = false, ended = true, durationMs = 11_960)
		parseGrowingList(head) shouldBe GrowingList(0, caughtUp = false, ended = false)
		parseGrowingList("<html>not found</html>") shouldBe null
		parseGrowingList("") shouldBe null
		parseGrowingList(null) shouldBe null
	}

	test("Watch live and a resume wait for a list still reading in, from the start never, nothing past 60 s (#253)") {
		val cold = GrowingList(10, caughtUp = false, ended = false)
		growingListWaits(cold, live = true, startMs = 0, waitedMs = 0) shouldBe true
		growingListWaits(cold, live = false, startMs = 1_200_000, waitedMs = 5_000) shouldBe true
		growingListWaits(cold, live = false, startMs = 0, waitedMs = 0) shouldBe false
		growingListWaits(cold, live = true, startMs = 0, waitedMs = GROWING_LIST_WAIT_MS) shouldBe false
		growingListWaits(cold.copy(caughtUp = true), live = true, startMs = 0, waitedMs = 0) shouldBe false
		growingListWaits(cold.copy(ended = true), live = true, startMs = 0, waitedMs = 0) shouldBe false
	}

	test("the list is used only where Jellyfin's remux would copy every stream, on Jellyfin, not after it failed (#253)") {
		fun usable(u: String? = hls, video: String? = "h264", audio: Map<Int, String> = aac, default: Int? = 1,
			picked: Int? = null, emby: Boolean = false, failed: Boolean = false) =
			growingListUsable(u, video, audio, default, picked, emby, failed)
		usable() shouldBe true
		usable(picked = 1) shouldBe true
		usable(u = null) shouldBe false
		usable(emby = true) shouldBe false
		usable(failed = true) shouldBe false
		usable(video = "hevc", u = hls.replace("h264,hevc", "h264")) shouldBe false
		usable(audio = mapOf(1 to "mp2")) shouldBe false
		// A track the person picked that isn't the default: the list would play the player's own default
		usable(audio = mapOf(1 to "aac", 2 to "aac"), picked = 2) shouldBe false
		usable(audio = mapOf(1 to "aac", 2 to "aac"), default = null, picked = 1) shouldBe true
	}

	test("the list starts just behind its end for Watch live, at 1 ms from the start (0 is the default to Media3), else at the position (#253)") {
		growingListStartMs(live = true, positionMs = 0, listMs = 3_600_000) shouldBe 3_600_000 - GROWING_EDGE_MARGIN_MS
		growingListStartMs(live = true, positionMs = 0, listMs = 4_000) shouldBe 1L
		growingListStartMs(live = true, positionMs = 0, listMs = 0) shouldBe 1L
		growingListStartMs(live = false, positionMs = 0, listMs = 3_600_000) shouldBe 1L
		growingListStartMs(live = false, positionMs = -3, listMs = 3_600_000) shouldBe 1L
		growingListStartMs(live = false, positionMs = 1_470_000, listMs = 3_600_000) shouldBe 1_470_000L
		growingListStartMs(live = false, positionMs = 9_000_000, listMs = 3_600_000) shouldBe 3_600_000 - GROWING_EDGE_MARGIN_MS
	}
})
