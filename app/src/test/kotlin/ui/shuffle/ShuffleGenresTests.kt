package org.jellyfin.androidtv.ui.shuffle

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.ui.browsing.v2.genresRequest
import org.jellyfin.sdk.model.api.BaseItemKind.MOVIE
import org.jellyfin.sdk.model.api.BaseItemKind.SERIES
import org.jellyfin.sdk.model.api.CollectionType

/** Shuffle by genre also offered the TV guide's genres, which hold nothing it can play. */
class ShuffleGenresTests : FunSpec({
	test("the genres offered are those of what the shuffle picks from") {
		genresRequest(null, shuffleItemTypes("both", null)).includeItemTypes shouldBe setOf(MOVIE, SERIES)
		genresRequest(null, shuffleItemTypes("movies", null)).includeItemTypes shouldBe setOf(MOVIE)
		genresRequest(null, shuffleItemTypes("tv", null)).includeItemTypes shouldBe setOf(SERIES)
	}

	test("a library's own kind wins over the person's choice") {
		shuffleItemTypes("tv", CollectionType.MOVIES) shouldBe setOf(MOVIE)
		shuffleItemTypes("movies", CollectionType.TVSHOWS) shouldBe setOf(SERIES)
	}
})
