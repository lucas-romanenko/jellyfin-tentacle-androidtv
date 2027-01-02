package org.jellyfin.androidtv.ui.browsing.v2

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** Where the focus goes in Recordings when a card went, and on the way back from a page. */
class RecordingsPlaceTests : FunSpec({
	val ids = listOf("a", "b", "c", "d")

	test("back on the one that was left, also when it moved") {
		placeToFocus(ids, RecordingsPlace("c", 2)) shouldBe "c"
		placeToFocus(listOf("new") + ids, RecordingsPlace("c", 2)) shouldBe "c"
	}

	test("it went: the one in its place, or the last one when it was the last") {
		placeToFocus(listOf("a", "b", "d"), RecordingsPlace("c", 2)) shouldBe "d"
		placeToFocus(listOf("a", "b", "c"), RecordingsPlace("d", 3)) shouldBe "c"
	}

	test("nothing focused before: the first; nothing there: none") {
		placeToFocus(ids, null) shouldBe "a"
		placeToFocus(emptyList(), RecordingsPlace("c", 2)) shouldBe null
	}

	test("the focus moves only when the focused card went") {
		focusedCardWent(ids, ids - "c", "c", hasFocus = true) shouldBe true
		focusedCardWent(ids, ids - "a", "c", hasFocus = true) shouldBe false
		focusedCardWent(ids, listOf("new") + ids, "c", hasFocus = true) shouldBe false
	}

	test("a list that changes while the focus is in the top bar doesn't take it") {
		focusedCardWent(ids, ids - "c", "c", hasFocus = false) shouldBe false
		focusedCardWent(ids, ids - "c", null, hasFocus = true) shouldBe false
	}
})
