package org.jellyfin.androidtv.ui.livetv

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Moving between channels keeps the guide on the time the person is looking at: a programme
 * already on screen doesn't scroll the grid to its start (Android's own rule did, so the time
 * window jumped back and forth from row to row).
 */
class GuideFocusScrollTests : FunSpec({
	// The visible span: 1000..2600 px (the grid scrolled to 9:30 at 10 px a minute, say).
	val l = 1000
	val r = 2600
	val min = 160      // a tenth of the width, as the guide sets it

	test("a long programme that began before the left edge keeps the grid where it is") {
		// 8:00-10:00 while 9:30 is at the left edge: Android would scroll back 900 px
		guideFocusScrollDelta(stock = -900, left = 100, right = 1300, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe 0
	}

	test("one running past the right edge keeps it too") {
		guideFocusScrollDelta(stock = 500, left = 2000, right = 3500, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe 0
	}

	test("a programme wider than the screen, showing across it, keeps it") {
		guideFocusScrollDelta(stock = -800, left = 200, right = 4000, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe 0
	}

	test("one off screen scrolls as Android would") {
		guideFocusScrollDelta(stock = 700, left = 2800, right = 3300, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe 700
		guideFocusScrollDelta(stock = -600, left = 300, right = 900, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe -600
	}

	test("a sliver at the edge scrolls") {
		// only 100 px of a 600 px programme show
		guideFocusScrollDelta(stock = 500, left = 2500, right = 3100, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe 500
	}

	test("a short programme must show whole to stay put") {
		// 150 px wide, 100 of it showing: less than its width and the minimum, so it scrolls
		guideFocusScrollDelta(stock = -50, left = 950, right = 1100, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe -50
		// all of it showing: Android wouldn't scroll either
		guideFocusScrollDelta(stock = 0, left = 1100, right = 1400, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe 0
	}

	test("exactly the minimum showing is enough; one pixel less isn't") {
		guideFocusScrollDelta(stock = 900, left = 2440, right = 3440, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe 0
		guideFocusScrollDelta(stock = 900, left = 2441, right = 3441, screenLeft = l, screenRight = r, minVisiblePx = min) shouldBe 900
	}

	test("switched off (0), Android's rule as before") {
		guideFocusScrollDelta(stock = -900, left = 100, right = 1300, screenLeft = l, screenRight = r, minVisiblePx = 0) shouldBe -900
	}

	val at = java.time.LocalDateTime.of(2026, 1, 1, 20, 0)

	test("Up and Down go on at the time the person is at, across a long programme") {
		// at 21:30 in a row of short shows, over a 20:00-22:00 film, the window from 21:00
		guideMoveTime(at.plusMinutes(90), at, at.plusHours(2), at.plusHours(1)) shouldBe at.plusMinutes(90)
	}

	test("a programme that began before the left edge counts from the edge, not its own start") {
		guideMoveTime(null, at, at.plusHours(2), at.plusHours(1)) shouldBe at.plusHours(1)
	}

	test("after Left or Right the programme's own start counts again") {
		guideMoveTime(at.plusMinutes(90), at.plusHours(3), at.plusHours(4), at.plusHours(2)) shouldBe at.plusHours(3)
	}

	test("a remembered time that has scrolled off screen is dropped") {
		guideMoveTime(at.plusMinutes(10), at, at.plusHours(2), at.plusHours(1)) shouldBe at.plusHours(1)
	}
})
