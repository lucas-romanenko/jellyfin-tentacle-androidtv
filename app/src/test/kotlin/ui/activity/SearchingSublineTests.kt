package org.jellyfin.androidtv.ui.activity

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.data.repository.ActivitySearching

/** The grey line under a Searching card's title (#260). */
class SearchingSublineTests : FunSpec({
	test("a show with an episode on disk says what is missing and what has arrived") {
		val item = ActivitySearching(title = "Lost", mediaType = "series", episode = "S01E01", episodesOnDisk = 1)
		searchingSubline(item) shouldBe "Missing S01E01 · 1 downloaded"
	}

	test("a show with nothing on disk says only what is missing") {
		val item = ActivitySearching(title = "Lost", mediaType = "series", episode = "S01E03 +2")
		searchingSubline(item) shouldBe "Missing S01E03 +2"
	}

	test("the requester still follows") {
		val item = ActivitySearching(title = "Lost", mediaType = "series", episode = "S01E01", episodesOnDisk = 3)
		searchingSubline(item, "for Abbie") shouldBe "Missing S01E01 · 3 downloaded · for Abbie"
	}

	test("movies stay as they are: the year, then the requester") {
		searchingSubline(ActivitySearching(title = "Heat", year = "1995")) shouldBe "1995"
		searchingSubline(ActivitySearching(title = "Heat", year = "1995"), "Abbie") shouldBe "1995 · Abbie"
		searchingSubline(ActivitySearching(title = "Heat")) shouldBe ""
	}

	test("a show without an episode label falls back to the year") {
		val item = ActivitySearching(title = "Lost", mediaType = "series", year = "2004", episodesOnDisk = 2)
		searchingSubline(item) shouldBe "2004 · 2 downloaded"
	}
})
