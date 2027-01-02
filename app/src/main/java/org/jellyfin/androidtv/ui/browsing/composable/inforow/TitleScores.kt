package org.jellyfin.androidtv.ui.browsing.composable.inforow

import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.util.Locale
import kotlin.math.roundToInt

/**
 * One score shown for a title. [source] is the [org.jellyfin.androidtv.data.repository.RatingIconProvider]
 * key ("imdb" or "tomatoes"), [percent] the score on a 0-100 scale (picks the fresh/rotten icon).
 */
data class TitleScore(
	val source: String,
	val label: String,
	val value: String,
	val percent: Int,
)

const val IMDB_SOURCE = "imdb"
const val TOMATOES_SOURCE = "tomatoes"

/**
 * The only two scores the app shows: IMDb and Rotten Tomatoes.
 *
 * Tentacle's server fills a movie's or series' `communityRating` with the IMDb score (0-10) and
 * `criticRating` with the Rotten Tomatoes percent (0-100). For every other kind (episodes,
 * seasons, ...) `communityRating` is TMDB's, so those show nothing. A missing or 0 score is left
 * out, never shown blank or as 0.
 */
fun titleScores(type: BaseItemKind?, communityRating: Float?, criticRating: Float?): List<TitleScore> {
	if (type != BaseItemKind.MOVIE && type != BaseItemKind.SERIES) return emptyList()

	return buildList {
		val imdb = communityRating?.takeIf { it.isFinite() }?.let { (it * 10f).roundToInt() / 10f }
		if (imdb != null && imdb > 0f && imdb <= 10f) {
			add(TitleScore(IMDB_SOURCE, "IMDb", String.format(Locale.ROOT, "%.1f", imdb), (imdb * 10f).roundToInt()))
		}

		val tomatoes = criticRating?.takeIf { it.isFinite() }?.roundToInt()
		if (tomatoes != null && tomatoes in 1..100) {
			add(TitleScore(TOMATOES_SOURCE, "Rotten Tomatoes", "$tomatoes%", tomatoes))
		}
	}
}

/** [titleScores] of an item. */
val BaseItemDto.titleScores: List<TitleScore>
	get() = titleScores(type, communityRating, criticRating)
