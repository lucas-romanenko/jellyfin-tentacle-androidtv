package org.jellyfin.androidtv.ui.livetv.catchup

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pure logic of replays (Live TV catch-up, server #867): where a replay is, where a seek lands,
 * why it ended, and how the "Replay earlier programmes" list is grouped. Times are epoch seconds.
 */
object CatchUpModel {
	/** The server reads replays by the minute and never closer than this to now. */
	const val LIVE_LAG_S = 60L

	/** A programme must have run this long before "Start from beginning" is offered. */
	const val START_OVER_MIN_S = 60L

	/** Each D-pad press moves the seek target this far. */
	const val SEEK_STEP_S = 60L

	/** The plugin takes and gives seconds or milliseconds: anything this big is milliseconds. */
	fun epochSeconds(value: Long): Long = if (value > 100_000_000_000L) value / 1000 else value

	fun floorMinute(epochS: Long): Long = Math.floorDiv(epochS, 60L) * 60L

	/** The earliest second of the programme the archive still has. */
	fun earliest(start: Long, oldest: Long?): Long = if (oldest != null && oldest > start) oldest else start

	/** The latest second that can be read now: the programme's end, or a minute behind live. */
	fun latest(end: Long, now: Long): Long = minOf(end, now - LIVE_LAG_S)

	/**
	 * Where the server really starts a read asked for [at]: floored to the minute, then kept
	 * between [earliest] and a minute behind now (the server's own clamp).
	 */
	fun openedAt(at: Long, start: Long, oldest: Long?, now: Long): Long {
		val low = earliest(start, oldest)
		val high = now - LIVE_LAG_S
		val floored = floorMinute(at)
		return if (high < low) low else floored.coerceIn(low, high)
	}

	/** The replay's place (epoch s): where the read opened plus how far the player has played. */
	fun position(openedAt: Long, playerPositionMs: Long): Long = openedAt + maxOf(0L, playerPositionMs) / 1000

	/** Seconds into the programme (shown as the elapsed time). */
	fun elapsed(position: Long, start: Long): Long = maxOf(0L, position - start)

	/** 0..1 along the programme's start..end, for the progress bar. */
	fun fraction(at: Long, start: Long, end: Long): Float {
		if (end <= start) return 0f
		return ((at - start).toFloat() / (end - start)).coerceIn(0f, 1f)
	}

	/** Whether the programme is still on, so the bar shows the live edge and "Watch live" is offered. */
	fun isOnNow(start: Long, end: Long, now: Long): Boolean = start <= now && end > now

	/** The live edge on the bar (null when the programme is over). */
	fun liveEdge(start: Long, end: Long, now: Long): Long? =
		if (isOnNow(start, end, now)) now - LIVE_LAG_S else null

	/**
	 * Where [steps] presses (negative = back) from [position] land, whole minutes, kept inside
	 * what can be read: the archive's start up to the programme's end or a minute behind now.
	 */
	fun seekTarget(position: Long, steps: Int, start: Long, end: Long, oldest: Long?, now: Long): Long {
		val low = earliest(start, oldest)
		val high = floorMinute(latest(end, now))
		val target = floorMinute(position + steps * SEEK_STEP_S)
		return if (high < low) low else target.coerceIn(low, high)
	}

	/** Why a replay's stream ended. */
	enum class EndReason {
		/** It played to the programme's end. */
		FINISHED,

		/** It reached now on a programme still on: live is the next thing to watch. */
		CAUGHT_UP,

		/** It stopped early (a recording took the connection, the provider dropped it). */
		STOPPED,
	}

	fun endReason(position: Long, start: Long, end: Long, now: Long): EndReason = when {
		position >= end - 90 -> EndReason.FINISHED
		isOnNow(start, end, now) && position >= now - LIVE_LAG_S - 90 -> EndReason.CAUGHT_UP
		else -> EndReason.STOPPED
	}

	/**
	 * Whether a read that ended for [reason] is opened again where it stopped: only when that is a
	 * later minute than the one it opened at, so each read brings the replay on and a provider that
	 * gives nothing more can't keep it asking.
	 */
	fun goesOn(reason: EndReason, openedAt: Long, position: Long): Boolean =
		reason == EndReason.STOPPED && floorMinute(position) > openedAt

	/** "Start from beginning" on what's on now: a replayable channel, and it began over a minute ago. */
	fun canStartOver(catchUpDays: Int?, start: Long?, end: Long?, now: Long): Boolean =
		catchUpDays != null && catchUpDays > 0 && start != null && end != null &&
			isOnNow(start, end, now) && now - start > START_OVER_MIN_S

	/** "Play from the start" on a programme that has ended and whose end is still in the archive. */
	fun canReplayAired(catchUpDays: Int?, start: Long?, end: Long?, now: Long): Boolean =
		catchUpDays != null && catchUpDays > 0 && start != null && end != null &&
			end <= now && end > now - catchUpDays * 86_400L

	/** How a day of the "Replay earlier programmes" list is headed. */
	enum class DayKind { TODAY, YESTERDAY, OTHER }

	fun dayKind(day: LocalDate, today: LocalDate): DayKind = when (day) {
		today -> DayKind.TODAY
		today.minusDays(1) -> DayKind.YESTERDAY
		else -> DayKind.OTHER
	}

	data class Day<T>(val date: LocalDate, val kind: DayKind, val items: List<T>)

	/**
	 * [items] by the local day they start, newest day first and newest first within it (the
	 * plugin's order, kept whatever it was), in [zone].
	 */
	fun <T> groupByDay(items: List<T>, start: (T) -> Long, now: Long, zone: ZoneId): List<Day<T>> {
		val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
		return items
			.sortedByDescending(start)
			.groupBy { Instant.ofEpochSecond(start(it)).atZone(zone).toLocalDate() }
			.map { (date, list) -> Day(date, dayKind(date, today), list) }
	}
}
