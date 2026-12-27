@file:JvmName("GuideFocusScroll")

package org.jellyfin.androidtv.ui.livetv

import java.time.LocalDateTime

/**
 * How far the guide's grid scrolls sideways when a programme takes focus. Android's own rule
 * ([android.widget.HorizontalScrollView]) brings a focused cell's start on screen, so moving
 * Down onto a 8:00-10:00 film while the guide shows 9:30 throws the whole grid back to 8:00,
 * and the next row's 9:30 show throws it forward again: the time the person is looking at
 * jumps on every row. Moving between rows (Up / Down), a cell already showing at least
 * [minVisiblePx] (or all of it, when it is narrower) keeps the grid where it is; one off
 * screen, or showing only a sliver, scrolls as Android would ([stock]). Left / Right along a
 * row are left to Android (ObservableHorizontalScrollView). The focused programme's title is
 * in the guide's header either way.
 */
fun guideFocusScrollDelta(stock: Int, left: Int, right: Int, screenLeft: Int, screenRight: Int, minVisiblePx: Int): Int {
	if (stock == 0 || minVisiblePx <= 0) return stock
	val visible = minOf(right, screenRight) - maxOf(left, screenLeft)
	return if (visible >= minOf(right - left, minVisiblePx)) 0 else stock
}

/**
 * The time Up and Down move at: where the person last was along a row ([current]), as long as the
 * focused programme ([start] to [end]) is on then and that time is on screen; else the programme's
 * start, or the left edge of the grid when it began before that. So Down over a long film goes on
 * to what is on at the same time, and Up comes back to where it began.
 */
fun guideMoveTime(current: LocalDateTime?, start: LocalDateTime, end: LocalDateTime, leftEdge: LocalDateTime): LocalDateTime {
	val shownFrom = maxOf(start, leftEdge)
	return if (current != null && current >= shownFrom && current < end) current else shownFrom
}
