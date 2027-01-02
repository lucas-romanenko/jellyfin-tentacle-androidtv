package org.jellyfin.androidtv.ui.livetv

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.CANCEL_RECORDING
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.CANCEL_SERIES
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.DETAILS
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.PLAY_FROM_START
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.RECORD
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.RECORD_SERIES
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.REPLAY_EARLIER
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.START_OVER
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.TUNE_TO_CHANNEL
import org.jellyfin.androidtv.ui.livetv.GuideProgrammeChoice.WATCH_NOW
import java.time.LocalDateTime

class GuideMenusTests : FunSpec({
	val now = LocalDateTime.of(2026, 10, 24, 20, 30)

	fun choices(
		start: LocalDateTime = now.minusMinutes(30),
		end: LocalDateTime = now.plusMinutes(30),
		canManage: Boolean = true,
		timerId: String? = null,
		seriesTimerId: String? = null,
		isSeries: Boolean = false,
		catchUpDays: Int? = null,
		hasProgramme: Boolean = true,
	) = guideProgrammeChoices(start, end, now, canManage, timerId, seriesTimerId, isSeries, catchUpDays, hasProgramme)

	test("no guide data: only what works without a programme") {
		choices(hasProgramme = false, isSeries = true) shouldBe listOf(WATCH_NOW)
		choices(start = now.plusHours(1), end = now.plusHours(2), hasProgramme = false, isSeries = true) shouldBe listOf(TUNE_TO_CHANNEL)
	}

	test("on now on a channel that replays: Watch live, then Start from beginning; Replay earlier before Details") {
		val c = choices(catchUpDays = 3)
		c shouldBe listOf(WATCH_NOW, START_OVER, RECORD, REPLAY_EARLIER, DETAILS)
		guideOkAsks(c) shouldBe true
	}

	test("just begun: no Start from beginning yet, and OK tunes at once") {
		val c = choices(start = now.minusSeconds(30), catchUpDays = 3)
		c shouldBe listOf(WATCH_NOW, RECORD, REPLAY_EARLIER, DETAILS)
		guideOkAsks(c) shouldBe false
	}

	test("over, still kept: Play from the start first, then Tune to channel") {
		val c = choices(start = now.minusHours(2), end = now.minusHours(1), catchUpDays = 3)
		c shouldBe listOf(PLAY_FROM_START, TUNE_TO_CHANNEL, REPLAY_EARLIER, DETAILS)
		guideOkAsks(c) shouldBe true
	}

	test("over, older than the channel keeps: no replay of it") {
		choices(start = now.minusDays(4), end = now.minusDays(4).plusHours(1), catchUpDays = 3) shouldBe
			listOf(TUNE_TO_CHANNEL, REPLAY_EARLIER, DETAILS)
	}

	test("a channel that can't replay: the menu and OK as before") {
		val c = choices(start = now.minusHours(2), end = now.minusHours(1))
		c shouldBe listOf(TUNE_TO_CHANNEL, DETAILS)
		guideOkAsks(choices()) shouldBe false
	}

	test("a channel name: the menu only on channels that replay, its star after the list") {
		guideChannelChoices(isFavorite = false, catchUpDays = null) shouldBe null
		guideChannelChoices(isFavorite = true, catchUpDays = 0) shouldBe null
		guideChannelChoices(isFavorite = false, catchUpDays = 7) shouldBe
			listOf(GuideChannelChoice.REPLAY_EARLIER, GuideChannelChoice.ADD_FAVORITE)
		guideChannelChoices(isFavorite = true, catchUpDays = 7) shouldBe
			listOf(GuideChannelChoice.REPLAY_EARLIER, GuideChannelChoice.REMOVE_FAVORITE)
	}

	test("on now: Watch now, Record this, Details; never a Favorite") {
		choices() shouldBe listOf(WATCH_NOW, RECORD, DETAILS)
	}

	test("a series later tonight: Tune to channel, Record this, Record every episode, Details") {
		choices(start = now.plusHours(1), end = now.plusHours(2), isSeries = true) shouldBe
			listOf(TUNE_TO_CHANNEL, RECORD, RECORD_SERIES, DETAILS)
	}

	test("already booked: the cancels instead") {
		choices(timerId = "t", seriesTimerId = "s", isSeries = true) shouldBe
			listOf(WATCH_NOW, CANCEL_RECORDING, CANCEL_SERIES, DETAILS)
	}

	test("someone who may not manage recordings: only watch and details") {
		choices(canManage = false, isSeries = true) shouldBe listOf(WATCH_NOW, DETAILS)
	}

	test("over: nothing to record") {
		choices(start = now.minusHours(2), end = now.minusHours(1), isSeries = true) shouldBe listOf(TUNE_TO_CHANNEL, DETAILS)
	}

	test("every episode: for anything but a film, as the guide marks nothing a series") {
		guideProgrammeHasEpisodes(isSeries = null, isMovie = null) shouldBe true
		guideProgrammeHasEpisodes(isSeries = true, isMovie = null) shouldBe true
		guideProgrammeHasEpisodes(isSeries = null, isMovie = true) shouldBe false
		guideProgrammeHasEpisodes(isSeries = true, isMovie = true) shouldBe true
	}

	test("a channel's name: star at once, ask before taking it off") {
		guideFavoriteStep(isFavorite = false) shouldBe GuideFavoriteStep.ADD
		guideFavoriteStep(isFavorite = true) shouldBe GuideFavoriteStep.CONFIRM_REMOVE
	}
})
