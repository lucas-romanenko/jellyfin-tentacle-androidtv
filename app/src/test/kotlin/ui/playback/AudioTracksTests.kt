package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType

private fun stream(index: Int, type: MediaStreamType, language: String? = null, external: Boolean = false) = MediaStream(
	index = index,
	type = type,
	language = language,
	isExternal = external,
	isInterlaced = false,
	isDefault = false,
	isForced = false,
	isHearingImpaired = false,
	isTextSubtitleStream = type == MediaStreamType.SUBTITLE,
	supportsExternalStream = type == MediaStreamType.SUBTITLE,
	videoRange = org.jellyfin.sdk.model.api.VideoRange.UNKNOWN,
	videoRangeType = org.jellyfin.sdk.model.api.VideoRangeType.UNKNOWN,
	audioSpatialFormat = org.jellyfin.sdk.model.api.AudioSpatialFormat.NONE,
)

private fun video(index: Int) = stream(index, MediaStreamType.VIDEO)
private fun audio(index: Int, language: String? = null) = stream(index, MediaStreamType.AUDIO, language)
private fun sub(index: Int, language: String? = "eng") = stream(index, MediaStreamType.SUBTITLE, language)
private fun outside(index: Int, language: String? = "eng") = stream(index, MediaStreamType.SUBTITLE, language, external = true)

/** What the player would play for Jellyfin's [index] and what that is in Jellyfin's numbers again. */
private fun thereAndBack(streams: List<MediaStream>, index: Int, numbers: List<Int>): Pair<Int?, Int?> {
	val number = playerAudioNumber(streams, index, numbers)
	return number to number?.let { jellyfinAudioIndex(streams, it, numbers) }
}

/**
 * The sound's number is no fixed thing: a subtitle that arrives next to the file moves it, and
 * Tentacle lists the outside subtitles last. Taken for one, the title restarted for ever.
 */
class AudioTracksTests : FunSpec({
	test("an episode whose subtitles arrived after Play was pressed: the same sound has a new number") {
		// A season played in one go: the queue knew episode 7 without the two files Tentacle wrote a second later
		val queue = listOf(video(0), audio(1, "eng"), sub(2), sub(3))
		val answer = listOf(video(2), audio(3, "eng"), outside(0), outside(1))
		audioIndexIn(answer, 1, queue) shouldBe 3
		// Asked again with the answer's own number: nothing left to correct
		audioIndexIn(answer, 3, answer) shouldBe 3
	}

	test("two languages: the wanted one, not the one that has its old number now") {
		val queue = listOf(video(0), audio(1, "lit"), audio(2, "eng"))
		val answer = listOf(outside(0), video(1), audio(2, "lit"), audio(3, "eng"))
		audioIndexIn(answer, 2, queue) shouldBe 3
		audioIndexIn(answer, 1, queue) shouldBe 2
	}

	test("a second track in the same language (commentary) keeps its place") {
		val queue = listOf(video(0), audio(1, "eng"), audio(2, "eng"))
		val answer = listOf(outside(0), video(1), audio(2, "eng"), audio(3, "eng"))
		audioIndexIn(answer, 2, queue) shouldBe 3
	}

	test("the next episode's file has other tracks: by language") {
		val episode = listOf(outside(0), video(1), audio(2, "eng"), audio(3, "fre"))
		val next = listOf(video(0), audio(1, "fre"), audio(2, "ger"), audio(3, "eng"))
		audioIndexIn(next, 2, episode) shouldBe 3
		audioIndexIn(next, 3, episode) shouldBe 1
	}

	test("a track without a language: by place in the same file, never a number that is no sound") {
		audioIndexIn(listOf(outside(0), video(1), audio(2)), 1, listOf(video(0), audio(1))) shouldBe 2
		audioIndexIn(listOf(outside(0), video(1), audio(2), audio(3)), 1, listOf(video(0), audio(1))) shouldBe null
	}

	test("the answer has no such track: the server's choice") {
		audioIndexIn(listOf(video(0), audio(1, "fre")), 1, listOf(video(0), audio(1, "eng"))) shouldBe null
		audioIndexIn(listOf(video(0)), 1, listOf(video(0), audio(1, "eng"))) shouldBe null
	}

	test("nothing moved, or the old list is unknown: the number as it was") {
		val streams = listOf(video(0), audio(1, "eng"), audio(2, "lit"), sub(3))
		audioIndexIn(streams, 2, streams) shouldBe 2
		audioIndexIn(streams, 2, null) shouldBe 2
		audioIndexIn(streams, 0, null) shouldBe null
	}

	test("sound in a file beside the title keeps its number") {
		val streams = listOf(stream(0, MediaStreamType.AUDIO, "lit", external = true), video(1), audio(2, "eng"))
		audioIndexIn(streams, 0, streams) shouldBe 0
		audioTrack(streams, 0)?.language shouldBe "lit"
		// but the player, which only has the file, can't switch to it
		playerAudioNumber(streams, 0, listOf(1)) shouldBe null
	}

	test("the player's track, with the outside subtitle first as Jellyfin lists it") {
		thereAndBack(listOf(outside(0), video(1), audio(2, "eng"), sub(3), sub(4)), 2, listOf(1)) shouldBe (1 to 2)
	}

	test("the player's track, with the outside subtitle last as Tentacle lists it") {
		// A provider episode: one outside subtitle, the two inside the stream left out
		thereAndBack(listOf(video(1), audio(2, "eng"), outside(0)), 2, listOf(1)) shouldBe (1 to 2)
	}

	test("the player's track, with outside subtitles in other languages left out of the list") {
		// Jellyfin numbered three outside files (0-2); only the English one is in the list
		thereAndBack(listOf(video(3), audio(4, "eng"), audio(5, "lit"), outside(0)), 5, listOf(1, 2)) shouldBe (2 to 5)
	}

	test("thirteen languages and an outside subtitle: each is its own") {
		val streams = listOf(video(1)) + (2..14).map { audio(it, "l$it") } + outside(0)
		for (index in 2..14) thereAndBack(streams, index, (1..13).toList()) shouldBe (index - 1 to index)
	}

	test("a file that starts with its subtitles, or has a data track before the sound") {
		thereAndBack(listOf(sub(0), video(1), audio(2, "eng")), 2, listOf(2)) shouldBe (2 to 2)
		thereAndBack(listOf(video(0), stream(1, MediaStreamType.DATA), audio(2, "eng")), 2, listOf(1)) shouldBe (1 to 2)
	}

	test("the player reads fewer tracks than Jellyfin lists: counted from the file's first track, as before") {
		val streams = listOf(outside(0), video(1), audio(2, "eng"), audio(3, "eng"), audio(4, "fre"))
		thereAndBack(streams, 2, listOf(1, 3)) shouldBe (1 to 2)
		thereAndBack(streams, 4, listOf(1, 3)) shouldBe (3 to 4)
		playerAudioNumber(streams, 3, listOf(1, 3)) shouldBe null
	}

	test("a number that is no sound has no player track") {
		val streams = listOf(video(1), audio(2, "eng"), outside(0))
		for (index in listOf(-1, 0, 1, 3)) playerAudioNumber(streams, index, listOf(1)) shouldBe null
		playerAudioNumber(null, 1, listOf(1)) shouldBe null
		jellyfinAudioIndex(null, 1, listOf(1)) shouldBe null
	}

	test("the player's numbers, with and without outside subtitles; an HLS rendition has a name") {
		playerTrackNumber("1") shouldBe 1
		playerTrackNumber("0:1") shouldBe 1
		playerTrackNumber("main:audio") shouldBe null
		playerTrackNumber("audio") shouldBe null
	}
})
