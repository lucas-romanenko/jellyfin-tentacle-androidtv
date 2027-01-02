package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class StartPositionTests : FunSpec({
	fun open(positionMs: Long, live: Boolean = false, growing: Boolean = false, group: Boolean = false) =
		openStreamAt(positionMs, live, growing, group)

	test("a resumed title is opened at its resume point") {
		open(3_552_549) shouldBe 3_552_549
	}

	test("from the beginning: the player's own default") {
		open(0) shouldBe 0
		open(-1) shouldBe 0
	}

	test("live TV, a recording still recording and a SyncPlay group keep the seek after the start") {
		open(3_552_549, live = true) shouldBe 0
		open(3_552_549, growing = true) shouldBe 0
		open(3_552_549, group = true) shouldBe 0
	}

	test("a stream that began at the asked position needs no seek") {
		startedAt(3_552_549, 3_552_549) shouldBe true
		startedAt(3_553_100, 3_552_549) shouldBe true
		startedAt(3_551_900, 3_552_549) shouldBe true
	}

	test("a stream that can't be sought began at 0:00 and still needs it") {
		startedAt(0, 3_552_549) shouldBe false
		startedAt(700, 3_552_549) shouldBe false
	}
})
