package org.jellyfin.androidtv.ui.browsing.v2

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import java.time.LocalDateTime
import java.util.UUID

/**
 * A long Favorites row as a page (#1123), the same rules as Tentacle web's "See all": the card past
 * 20 titles, the sorts each row offers, "Not watched yet", and focus coming back to the card.
 */
class FavoritesPageTests : FunSpec({
	fun film(
		name: String,
		premiere: LocalDateTime? = null,
		year: Int? = null,
		rating: Float? = null,
		minutes: Long? = null,
		played: Boolean = false,
	) = BaseItemDto(
		id = UUID.randomUUID(),
		type = BaseItemKind.MOVIE,
		name = name,
		premiereDate = premiere,
		productionYear = year,
		communityRating = rating,
		runTimeTicks = minutes?.let { it * 60 * 10_000_000 },
		userData = UserItemDataDto(
			playbackPositionTicks = 0,
			playCount = 0,
			isFavorite = true,
			played = played,
			key = name,
			itemId = UUID.randomUUID(),
		),
	)

	fun channel(name: String, number: String?) = BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.TV_CHANNEL, name = name, number = number)

	val zodiac = film("Zodiac", premiere = LocalDateTime.of(2007, 3, 2, 0, 0), rating = 7.7f, minutes = 157)
	val amelie = film("Amélie", premiere = LocalDateTime.of(2001, 4, 25, 0, 0), rating = 8.3f, minutes = 122, played = true)
	val barbie = film("Barbie", year = 2023, rating = 6.9f, minutes = 114)
	val unknown = film("Untitled")
	val films = listOf(zodiac, amelie, barbie, unknown)

	fun names(list: List<BaseItemDto>) = list.map { it.name }

	test("exactly 20 titles: no See all card; 21: the card") {
		val twenty = FavoriteRow(FavoriteRowKind.MOVIES, List(20) { film("F$it") })
		val twentyOne = FavoriteRow(FavoriteRowKind.MOVIES, List(21) { film("F$it") })
		hasSeeAll(twenty) shouldBe false
		hasSeeAll(twentyOne) shouldBe true
	}

	test("each row offers the web's sorts; channels have no Not watched yet") {
		sortsFor(FavoriteRowKind.MOVIES) shouldContainExactly listOf(FavoriteSort.A_TO_Z, FavoriteSort.NEWEST, FavoriteSort.BEST_RATED, FavoriteSort.SHORTEST, FavoriteSort.SURPRISE)
		sortsFor(FavoriteRowKind.SHOWS) shouldContainExactly listOf(FavoriteSort.A_TO_Z, FavoriteSort.NEWEST, FavoriteSort.BEST_RATED, FavoriteSort.SURPRISE)
		sortsFor(FavoriteRowKind.CHANNELS) shouldContainExactly listOf(FavoriteSort.CHANNEL_NUMBER, FavoriteSort.A_TO_Z)
		offersNotWatched(FavoriteRowKind.CHANNELS) shouldBe false
		offersNotWatched(FavoriteRowKind.MOVIES) shouldBe true
	}

	test("A to Z folds accents and case") {
		names(favoritePageItems(FavoriteRowKind.MOVIES, films, FavoriteSort.A_TO_Z, false)) shouldContainExactly listOf("Amélie", "Barbie", "Untitled", "Zodiac")
	}

	test("newest, best rated, shortest: titles without a value last") {
		names(favoritePageItems(FavoriteRowKind.MOVIES, films, FavoriteSort.NEWEST, false)) shouldContainExactly listOf("Barbie", "Zodiac", "Amélie", "Untitled")
		names(favoritePageItems(FavoriteRowKind.MOVIES, films, FavoriteSort.BEST_RATED, false)) shouldContainExactly listOf("Amélie", "Zodiac", "Barbie", "Untitled")
		names(favoritePageItems(FavoriteRowKind.MOVIES, films, FavoriteSort.SHORTEST, false)) shouldContainExactly listOf("Barbie", "Amélie", "Zodiac", "Untitled")
	}

	test("Surprise me keeps every title, the same seed the same order, and a new title doesn't reshuffle the rest") {
		val many = List(30) { film("F$it") }
		val once = favoritePageItems(FavoriteRowKind.MOVIES, many, FavoriteSort.SURPRISE, false, seed = 7)
		once shouldContainExactlyInAnyOrder many
		favoritePageItems(FavoriteRowKind.MOVIES, many, FavoriteSort.SURPRISE, false, seed = 7) shouldContainExactly once
		val added = favoritePageItems(FavoriteRowKind.MOVIES, many + film("New"), FavoriteSort.SURPRISE, false, seed = 7)
		added.filter { it in many } shouldContainExactly once
	}

	test("Not watched yet leaves out watched titles; the count says how many of all") {
		val shown = favoritePageItems(FavoriteRowKind.MOVIES, films, FavoriteSort.A_TO_Z, notWatched = true)
		names(shown) shouldContainExactly listOf("Barbie", "Untitled", "Zodiac")
		favoritePageCount(shown.size, films.size) shouldBe "3 of 4"
		favoritePageCount(4, 4) shouldBe "4"
		favoritePageCount(40, 1120, { "#$it" }) { a, b -> "$a de $b" } shouldBe "#40 de #1120"
	}

	test("channels: by number (5.1 after 5), without one last; A to Z") {
		val cbc = channel("CBC", "5")
		val ctv = channel("CTV", "5.1")
		val tsn = channel("TSN", "12")
		val odd = channel("Event", null)
		val list = listOf(tsn, odd, ctv, cbc)
		names(favoritePageItems(FavoriteRowKind.CHANNELS, list, FavoriteSort.CHANNEL_NUMBER, notWatched = true)) shouldContainExactly listOf("CBC", "CTV", "TSN", "Event")
		names(favoritePageItems(FavoriteRowKind.CHANNELS, list, FavoriteSort.A_TO_Z, false)) shouldContainExactly listOf("CBC", "CTV", "Event", "TSN")
		// A sort the row doesn't offer falls back to its first
		names(favoritePageItems(FavoriteRowKind.CHANNELS, list, FavoriteSort.SHORTEST, false)) shouldContainExactly listOf("CBC", "CTV", "TSN", "Event")
	}

	test("channels: subchannels by their parts (9.2 before 9.10), 7-1 the same as 7.1") {
		val list = listOf(channel("Ten", "9.10"), channel("Two", "9.2"), channel("One", "9.1"), channel("Seven", "7-1"), channel("Nine", "9"))
		names(favoritePageItems(FavoriteRowKind.CHANNELS, list, FavoriteSort.CHANNEL_NUMBER, false)) shouldContainExactly listOf("Seven", "Nine", "One", "Two", "Ten")
	}

	test("Not watched yet reloads on a watched mark that flips, not on play-position saves") {
		val z = zodiac.id.toString()
		notWatchedChanged(FavoriteRowKind.MOVIES, films, listOf(WatchedMark(z, played = false, position = 600))) shouldBe false
		notWatchedChanged(FavoriteRowKind.MOVIES, films, listOf(WatchedMark(z, played = true, position = 0))) shouldBe true
		notWatchedChanged(FavoriteRowKind.MOVIES, films, listOf(WatchedMark(amelie.id.toString(), played = true, position = 900))) shouldBe false
		notWatchedChanged(FavoriteRowKind.MOVIES, films, listOf(WatchedMark("not-a-favourite", played = true, position = 0))) shouldBe false
		// Shows: an episode (not in the row) watched to the end counts, a position save doesn't
		notWatchedChanged(FavoriteRowKind.SHOWS, emptyList(), listOf(WatchedMark("episode", played = true, position = 0))) shouldBe true
		notWatchedChanged(FavoriteRowKind.SHOWS, emptyList(), listOf(WatchedMark("episode", played = true, position = 1200))) shouldBe false
		notWatchedChanged(FavoriteRowKind.SHOWS, emptyList(), listOf(WatchedMark("episode", played = false, position = 1200))) shouldBe false
		notWatchedChanged(FavoriteRowKind.CHANNELS, emptyList(), listOf(WatchedMark("x", played = true, position = 0))) shouldBe false
		// A reload is on its way after z was marked watched; marked unwatched again before it lands
		notWatchedChanged(FavoriteRowKind.MOVIES, films, listOf(WatchedMark(z, played = false, position = 0)), mapOf(z to true)) shouldBe true
		notWatchedChanged(FavoriteRowKind.MOVIES, films, listOf(WatchedMark(z, played = true, position = 0)), mapOf(z to true)) shouldBe false
	}

	test("Back from the page: focus on the row's See all card while the row is still long") {
		val long = favoriteRows(List(21) { film("F$it") }, emptyList())
		favoriteFocusTarget(long, seeAllKey(FavoriteRowKind.MOVIES), FavoriteRowKind.MOVIES, 0) shouldBe seeAllKey(FavoriteRowKind.MOVIES)
		// The row shrank to 20 meanwhile: its first title
		val short = favoriteRows(long.single().items.take(20), emptyList())
		favoriteFocusTarget(short, seeAllKey(FavoriteRowKind.MOVIES), FavoriteRowKind.MOVIES, 0) shouldBe short.single().items.first().id.toString()
	}
})
