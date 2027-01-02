package org.jellyfin.androidtv.ui.browsing.composable.inforow

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.util.UUID

/**
 * Only IMDb and Rotten Tomatoes are shown, and only for movies and series: their communityRating is
 * IMDb's and criticRating Rotten Tomatoes' (Tentacle's server sets them); anything else is TMDB's.
 */
class TitleScoresTests : FunSpec({
	val imdb = TitleScore("imdb", "IMDb", "8.0", 80)
	val tomatoes = TitleScore("tomatoes", "Rotten Tomatoes", "94%", 94)

	test("a movie shows IMDb then Rotten Tomatoes") {
		titleScores(BaseItemKind.MOVIE, 8f, 94f).shouldContainExactly(imdb, tomatoes)
	}

	test("a series shows both too") {
		titleScores(BaseItemKind.SERIES, 8f, 94f).shouldContainExactly(imdb, tomatoes)
	}

	test("a title missing one shows only the other") {
		titleScores(BaseItemKind.MOVIE, null, 94f).shouldContainExactly(tomatoes)
		titleScores(BaseItemKind.MOVIE, 8f, null).shouldContainExactly(imdb)
	}

	test("0 means unknown, never shown") {
		titleScores(BaseItemKind.MOVIE, 0f, 0f).shouldBeEmpty()
		titleScores(BaseItemKind.SERIES, 0f, 61f).shouldContainExactly(TitleScore("tomatoes", "Rotten Tomatoes", "61%", 61))
	}

	test("missing both shows nothing") {
		titleScores(BaseItemKind.MOVIE, null, null).shouldBeEmpty()
	}

	test("episodes, seasons and other kinds show nothing: their community rating is TMDB's") {
		titleScores(BaseItemKind.EPISODE, 8f, 94f).shouldBeEmpty()
		titleScores(BaseItemKind.SEASON, 8f, 94f).shouldBeEmpty()
		titleScores(BaseItemKind.BOX_SET, 8f, 94f).shouldBeEmpty()
		titleScores(null, 8f, 94f).shouldBeEmpty()
	}

	test("IMDb has one decimal, Rotten Tomatoes a whole percent") {
		titleScores(BaseItemKind.MOVIE, 7.66f, 59.6f).shouldContainExactly(
			TitleScore("imdb", "IMDb", "7.7", 77),
			TitleScore("tomatoes", "Rotten Tomatoes", "60%", 60),
		)
	}

	test("out of range or not a number is left out") {
		titleScores(BaseItemKind.MOVIE, 11f, 101f).shouldBeEmpty()
		titleScores(BaseItemKind.MOVIE, Float.NaN, -5f).shouldBeEmpty()
		titleScores(BaseItemKind.MOVIE, 0.01f, 0.2f).shouldBeEmpty()
	}

	test("an item's scores come from its type and ratings") {
		BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.MOVIE, communityRating = 8f, criticRating = 94f)
			.titleScores.shouldContainExactly(imdb, tomatoes)
		BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.EPISODE, communityRating = 8f, criticRating = 94f)
			.titleScores.shouldBeEmpty()
	}
})
