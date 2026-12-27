package org.jellyfin.androidtv.ui.livetv

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.data.repository.CatchUpChannel
import org.jellyfin.androidtv.data.repository.CatchUpChannels
import org.jellyfin.androidtv.data.repository.CatchUpProgrammes
import org.jellyfin.androidtv.data.repository.catchUpChannelMap
import org.jellyfin.androidtv.data.repository.catchUpKey
import org.jellyfin.androidtv.data.repository.multiViewJson
import org.jellyfin.androidtv.ui.livetv.catchup.CatchUpModel
import org.jellyfin.androidtv.ui.livetv.catchup.CatchUpModel.DayKind
import org.jellyfin.androidtv.ui.livetv.catchup.CatchUpModel.EndReason
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Replays (server #867): position, seeking, why a replay ended, the day list, the channel lookup. */
class CatchUpModelTests : FunSpec({
	val zone = ZoneId.of("America/Toronto")
	fun at(day: Int, hour: Int, minute: Int, second: Int = 0) =
		ZonedDateTime.of(2026, 12, day, hour, minute, second, 0, zone).toEpochSecond()

	// A programme 19:00-20:00 on the 26th; it's 19:30:20 now
	val start = at(26, 19, 0)
	val end = at(26, 20, 0)
	val now = at(26, 19, 30, 20)

	test("seconds and milliseconds both read as seconds") {
		CatchUpModel.epochSeconds(1_766_790_000L) shouldBe 1_766_790_000L
		CatchUpModel.epochSeconds(1_766_790_000_000L) shouldBe 1_766_790_000L
	}

	test("a read opens at the whole minute asked, inside what can be read") {
		CatchUpModel.openedAt(at(26, 19, 12, 40), start, null, now) shouldBe at(26, 19, 12)
		// Before the programme or the archive's start: the later of the two
		CatchUpModel.openedAt(at(26, 18, 50), start, null, now) shouldBe start
		CatchUpModel.openedAt(start, start, at(26, 19, 5), now) shouldBe at(26, 19, 5)
		// Never closer than a minute to now
		CatchUpModel.openedAt(at(26, 19, 45), start, null, now) shouldBe now - 60
	}

	test("the place shown is where the read opened plus the player's position") {
		val opened = CatchUpModel.openedAt(at(26, 19, 12, 40), start, null, now)
		CatchUpModel.position(opened, 95_000) shouldBe at(26, 19, 13, 35)
		CatchUpModel.elapsed(CatchUpModel.position(opened, 95_000), start) shouldBe 13 * 60 + 35
		CatchUpModel.position(opened, -5) shouldBe opened
	}

	test("the bar: played part and the live edge of a programme still on") {
		CatchUpModel.fraction(at(26, 19, 15), start, end) shouldBe 0.25f
		CatchUpModel.fraction(at(26, 21, 0), start, end) shouldBe 1f
		CatchUpModel.liveEdge(start, end, now) shouldBe now - 60
		CatchUpModel.liveEdge(start, end, at(26, 20, 5)) shouldBe null
	}

	test("presses move a minute each, never before the start or past a minute behind live") {
		val pos = at(26, 19, 10, 30)
		CatchUpModel.seekTarget(pos, 1, start, end, null, now) shouldBe at(26, 19, 11)
		CatchUpModel.seekTarget(pos, -3, start, end, null, now) shouldBe at(26, 19, 7)
		CatchUpModel.seekTarget(pos, -30, start, end, null, now) shouldBe start
		CatchUpModel.seekTarget(pos, 40, start, end, null, now) shouldBe at(26, 19, 29)
		// Over: up to its end
		CatchUpModel.seekTarget(pos, 90, start, end, null, at(27, 9, 0)) shouldBe end
		// The archive starts later than the programme
		CatchUpModel.seekTarget(pos, -30, start, end, at(26, 19, 4), now) shouldBe at(26, 19, 4)
	}

	test("why a replay ended") {
		CatchUpModel.endReason(end - 30, start, end, at(27, 9, 0)) shouldBe EndReason.FINISHED
		CatchUpModel.endReason(now - 70, start, end, now) shouldBe EndReason.CAUGHT_UP
		CatchUpModel.endReason(at(26, 19, 10), start, end, now) shouldBe EndReason.STOPPED
		CatchUpModel.endReason(at(26, 19, 10), start, end, at(27, 9, 0)) shouldBe EndReason.STOPPED
	}

	test("a replay that stopped early goes on where it was, as long as each read brings it further") {
		CatchUpModel.goesOn(EndReason.STOPPED, start, start + 40 * 60) shouldBe true
		CatchUpModel.goesOn(EndReason.STOPPED, start, start + 60) shouldBe true
		CatchUpModel.goesOn(EndReason.STOPPED, start, start + 59) shouldBe false
		CatchUpModel.goesOn(EndReason.STOPPED, start, start) shouldBe false
		CatchUpModel.goesOn(EndReason.FINISHED, start, end - 30) shouldBe false
		CatchUpModel.goesOn(EndReason.CAUGHT_UP, start, now - 70) shouldBe false
	}

	test("a provider that cuts every read plays the programme to its end, one that gives nothing stops") {
		fun play(readS: Long): Pair<EndReason, Int> {
			val later = at(27, 9, 0)
			var opened = CatchUpModel.openedAt(start, start, null, later)
			var reads = 1
			while (true) {
				val position = opened + readS
				val reason = CatchUpModel.endReason(position, start, end, later)
				if (!CatchUpModel.goesOn(reason, opened, position)) return reason to reads
				opened = CatchUpModel.openedAt(position, start, null, later)
				reads++
			}
		}
		play(20 * 60 + 25).first shouldBe EndReason.FINISHED
		play(90).first shouldBe EndReason.FINISHED
		play(30) shouldBe (EndReason.STOPPED to 1)
	}

	test("Start from beginning: a channel that replays, on now, begun over a minute ago") {
		CatchUpModel.canStartOver(3, start, end, now) shouldBe true
		CatchUpModel.canStartOver(null, start, end, now) shouldBe false
		CatchUpModel.canStartOver(3, start, end, start + 50) shouldBe false
		CatchUpModel.canStartOver(3, start, end, at(26, 20, 1)) shouldBe false
		CatchUpModel.canStartOver(3, null, end, now) shouldBe false
	}

	test("Play from the start: over, and its end still within the days the channel keeps") {
		val later = at(28, 10, 0)
		CatchUpModel.canReplayAired(3, start, end, later) shouldBe true
		CatchUpModel.canReplayAired(1, start, end, later) shouldBe false
		CatchUpModel.canReplayAired(3, start, end, now) shouldBe false
		CatchUpModel.canReplayAired(0, start, end, later) shouldBe false
	}

	test("days: Today, Yesterday, then the date; newest first") {
		val today = LocalDate.of(2026, 12, 26)
		CatchUpModel.dayKind(today, today) shouldBe DayKind.TODAY
		CatchUpModel.dayKind(today.minusDays(1), today) shouldBe DayKind.YESTERDAY
		CatchUpModel.dayKind(today.minusDays(2), today) shouldBe DayKind.OTHER

		val starts = listOf(at(24, 23, 30), at(26, 0, 10), at(26, 19, 0), at(25, 23, 59), at(25, 8, 0))
		val days = CatchUpModel.groupByDay(starts, { it }, now, zone)
		days.map { it.kind } shouldBe listOf(DayKind.TODAY, DayKind.YESTERDAY, DayKind.OTHER)
		days.map { it.date } shouldBe listOf(today, today.minusDays(1), today.minusDays(2))
		days[0].items shouldBe listOf(at(26, 19, 0), at(26, 0, 10))
		days[1].items shouldBe listOf(at(25, 23, 59), at(25, 8, 0))
	}

	test("an empty list has no days") {
		CatchUpModel.groupByDay(emptyList<Long>(), { it }, now, zone) shouldBe emptyList()
	}

	test("the channel lookup: ids with or without dashes, channels with no days left out") {
		val map = catchUpChannelMap(
			CatchUpChannels(
				listOf(
					CatchUpChannel("ABCDEF0123456789abcdef0123456789", "c7", 3),
					CatchUpChannel("00000000000000000000000000000001", "c8", 0),
					CatchUpChannel("", "c9", 7),
				)
			)
		)
		map shouldBe mapOf("abcdef0123456789abcdef0123456789" to 3)
		map[catchUpKey("abcdef01-2345-6789-abcd-ef0123456789")] shouldBe 3
	}

	test("the plugin's answers parse, unknown and missing fields included") {
		val channels = multiViewJson.decodeFromString<CatchUpChannels>(
			"""{"channels":[{"item_id":"abc","key":"c7","days":3,"extra":1}]}"""
		)
		channels.channels.single().days shouldBe 3
		val programmes = multiViewJson.decodeFromString<CatchUpProgrammes>(
			"""{"days":3,"oldest":1766700000,"programmes":[{"title":"News","sub_title":null,"start":1766790000,"end":1766793600,"now":true,"partial":false}]}"""
		)
		programmes.programmes.single().now shouldBe true
		programmes.oldest shouldBe 1766700000L
	}
})
