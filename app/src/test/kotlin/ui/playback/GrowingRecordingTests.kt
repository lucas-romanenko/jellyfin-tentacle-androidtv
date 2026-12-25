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

	test("a resume waits for the server's remux to reach it, at most 45 s") {
		growingResumeReady(targetMs = 1_800_000, writtenMs = 600_000, waitedMs = 2_000) shouldBe false
		growingResumeReady(targetMs = 1_800_000, writtenMs = 1_810_000, waitedMs = 2_000) shouldBe true
		growingResumeReady(targetMs = 1_800_000, writtenMs = 600_000, waitedMs = 45_000) shouldBe true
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

	test("the length a recording should have by now, from its start") {
		val now = java.time.LocalDateTime.of(2026, 10, 31, 19, 35)
		growingExpectedMs(java.time.LocalDateTime.of(2026, 10, 31, 19, 0), now) shouldBe 35 * 60_000L
		growingExpectedMs(null, now) shouldBe 0
		growingExpectedMs(now.plusMinutes(5), now) shouldBe 0
		growingExpectedMs(now.minusDays(2), now) shouldBe 0
	}

	test("Watch live goes to the live end once the remux has caught up") {
		// Production, 30 Oct: the first playlist held 2:25 of a 35 min recording, the next all of it
		growingAtLiveEnd(writtenMs = 145_000, expectedMs = 2_100_000, grewMs = -1, overMs = -1, waitedMs = 500) shouldBe false
		growingAtLiveEnd(writtenMs = 2_096_000, expectedMs = 2_100_000, grewMs = 1_951_000, overMs = 3_000, waitedMs = 3_500) shouldBe true
		// Started late (expected too long): the growth at real time tells instead
		growingAtLiveEnd(writtenMs = 2_096_000, expectedMs = 5_100_000, grewMs = 1_951_000, overMs = 3_000, waitedMs = 3_500) shouldBe false
		growingAtLiveEnd(writtenMs = 2_099_000, expectedMs = 5_100_000, grewMs = 3_000, overMs = 3_000, waitedMs = 6_500) shouldBe true
		// Never longer than 45 s
		growingAtLiveEnd(writtenMs = 600_000, expectedMs = 5_100_000, grewMs = 60_000, overMs = 3_000, waitedMs = 45_000) shouldBe true
	}

	test("the position saved at a stop: under a minute is not started") {
		growingStopPosition(30_000) shouldBe 0
		growingStopPosition(0) shouldBe 0
		growingStopPosition(754_000) shouldBe 754_000
	}
	test("the remux is asked to start where the player is going, so it reads there at disk speed (#253)") {
		growingRemuxStartMs(positionMs = 1_470_000, startAtLive = false, expectedMs = 9_000_000) shouldBe 1_470_000
		growingRemuxStartMs(positionMs = 0, startAtLive = true, expectedMs = 14_400_000) shouldBe 14_400_000
		growingRemuxStartMs(positionMs = 0, startAtLive = false, expectedMs = 14_400_000) shouldBe 0
		growingRemuxStartMs(positionMs = 0, startAtLive = true, expectedMs = 0) shouldBe 0
		growingRemuxStartMs(positionMs = -5, startAtLive = false, expectedMs = 0) shouldBe 0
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
})
