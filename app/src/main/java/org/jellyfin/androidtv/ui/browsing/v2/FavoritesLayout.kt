package org.jellyfin.androidtv.ui.browsing.v2

import org.jellyfin.androidtv.ui.playback.segment.youtubeVideoId
import org.jellyfin.androidtv.util.sdk.isLiveTvRecording
import org.jellyfin.androidtv.util.sdk.youTubeChannelFromPath
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind

/**
 * The Favourites screen's rows (Lucas, 24 Oct: "should simply show row for favorite movies, row
 * for favorite shows and row for favorite channels"): films, shows, then the favourite channels.
 * A row with nothing in it isn't shown.
 */
enum class FavoriteRowKind(val wide: Boolean) {
	MOVIES(wide = false),
	SHOWS(wide = false),
	CHANNELS(wide = true),
}

data class FavoriteRow(val kind: FavoriteRowKind, val items: List<BaseItemDto>)

/**
 * True for a video from Tentacle's YouTube library, as Tentacle web's Favorites decides: its
 * "yt:<slug>" tag, the YouTube genre, its video id or its .strm folder. Not the bare "youtube"
 * tag: TMDB gives that keyword to ordinary films too (Bo Burnham: Inside).
 */
fun isFavoriteYouTubeVideo(item: BaseItemDto): Boolean {
	if (item.type != BaseItemKind.MOVIE && item.type != BaseItemKind.VIDEO) return false
	return item.tags.orEmpty().any { it.trim().startsWith("yt:", ignoreCase = true) }
		|| item.genres.orEmpty().any { it.trim().equals("YouTube", ignoreCase = true) }
		|| youtubeVideoId(item.providerIds) != null
		|| youTubeChannelFromPath(item.path) != null
}

/**
 * Sorts the favourites into rows: [items] (films and shows, one query) and [channels] (the
 * guide's favourite channels, in the guide's order). Recordings and YouTube videos are Movies to
 * Jellyfin but not films, so they stay out of Films.
 */
fun favoriteRows(items: List<BaseItemDto>, channels: List<BaseItemDto>): List<FavoriteRow> {
	val movies = items.filter { it.type == BaseItemKind.MOVIE && !it.isLiveTvRecording && !isFavoriteYouTubeVideo(it) }
	val shows = items.filter { it.type == BaseItemKind.SERIES }
	return listOf(
		FavoriteRow(FavoriteRowKind.MOVIES, movies.distinctById()),
		FavoriteRow(FavoriteRowKind.SHOWS, shows.distinctById()),
		FavoriteRow(FavoriteRowKind.CHANNELS, channels.distinctById()),
	).filter { it.items.isNotEmpty() }
}

/** The ids of every favourite shown, to tell whether a favourite change affects the screen. */
fun favoriteIds(rows: List<FavoriteRow>): Set<String> =
	rows.flatMapTo(HashSet()) { row -> row.items.map { it.id.toString() } }

/**
 * True when a UserDataChanged's [changes] (item id, favourite now) add or remove a favourite
 * the screen doesn't show as such: a play position or a watched mark alone changes nothing.
 */
fun favoritesChanged(shown: Set<String>, changes: List<Pair<String, Boolean>>): Boolean =
	changes.any { (id, favorite) -> favorite != (id in shown) }

/**
 * The card to focus: [lastId] while it is still a favourite (or a "See all" card still shown), else the card now at [lastIndex] in
 * the row it was in (its neighbour, when it was just removed), else the first card. Null when
 * there are no favourites.
 */
fun favoriteFocusTarget(
	rows: List<FavoriteRow>,
	lastId: String?,
	lastKind: FavoriteRowKind?,
	lastIndex: Int,
): String? {
	if (lastId != null && rows.any { row -> row.items.any { it.id.toString() == lastId } }) return lastId
	// The "See all" card, while its row is still long enough to have one
	if (lastId != null && rows.any { hasSeeAll(it) && seeAllKey(it.kind) == lastId }) return lastId
	val row = rows.firstOrNull { it.kind == lastKind }
	if (row != null) return row.items[lastIndex.coerceIn(0, row.items.size - 1)].id.toString()
	return rows.firstOrNull()?.items?.firstOrNull()?.id?.toString()
}

// ── A long row as a page ("See all", #1123) ────────────────────────────────────────────────
// As Tentacle web's Favorites (tentacle-favorites.js): a row of more than [SEE_ALL_OVER] titles
// gets a "See all N" card before its first title; it opens the whole row as a page with sorts and
// "Not watched yet". Drawn from the list the screen already holds; nothing is saved.

/** A row longer than this gets the "See all" card; rows of 20 or fewer look as before. */
const val SEE_ALL_OVER = 20

fun hasSeeAll(row: FavoriteRow): Boolean = row.items.size > SEE_ALL_OVER

/** The focus key of a row's "See all" card (never a Jellyfin id). */
fun seeAllKey(kind: FavoriteRowKind): String = "see-all:" + kind.name

/** The sorts of the page, with the web's words. */
enum class FavoriteSort {
	CHANNEL_NUMBER,
	A_TO_Z,
	NEWEST,
	BEST_RATED,
	SHORTEST,
	SURPRISE,
}

/** The sorts a row offers, the first being the one the page opens with (as the web's sortsFor). */
fun sortsFor(kind: FavoriteRowKind): List<FavoriteSort> = when (kind) {
	FavoriteRowKind.CHANNELS -> listOf(FavoriteSort.CHANNEL_NUMBER, FavoriteSort.A_TO_Z)
	FavoriteRowKind.MOVIES -> listOf(FavoriteSort.A_TO_Z, FavoriteSort.NEWEST, FavoriteSort.BEST_RATED, FavoriteSort.SHORTEST, FavoriteSort.SURPRISE)
	FavoriteRowKind.SHOWS -> listOf(FavoriteSort.A_TO_Z, FavoriteSort.NEWEST, FavoriteSort.BEST_RATED, FavoriteSort.SURPRISE)
}

/** Channels have no watched state: "Not watched yet" is for films and shows only. */
fun offersNotWatched(kind: FavoriteRowKind): Boolean = kind != FavoriteRowKind.CHANNELS

private val MARKS = Regex("\\p{Mn}+")

private fun fold(text: String?): String =
	java.text.Normalizer.normalize(text.orEmpty(), java.text.Normalizer.Form.NFD)
		.replace(MARKS, "")
		.lowercase()

private fun sortName(item: BaseItemDto): String = fold(item.sortName ?: item.name)

/** Release time as the web: the premiere date, else 1 January of the year. */
private fun released(item: BaseItemDto): Long? =
	item.premiereDate?.toLocalDate()?.toEpochDay()
		?: item.productionYear?.let { java.time.LocalDate.of(it, 1, 1).toEpochDay() }

/** A channel number as its whole-number parts ("5.10" → 5, 10), compared part by part: 5.2 before 5.10. */
private class ChannelNumber(val parts: List<Long>) : Comparable<ChannelNumber> {
	override fun compareTo(other: ChannelNumber): Int {
		for (i in 0 until minOf(parts.size, other.parts.size)) {
			val c = parts[i].compareTo(other.parts[i])
			if (c != 0) return c
		}
		return parts.size.compareTo(other.parts.size)
	}

	override fun equals(other: Any?): Boolean = other is ChannelNumber && parts == other.parts
	override fun hashCode(): Int = parts.hashCode()
}

private val CHANNEL_NUMBER_SPLIT = Regex("[.\\-\\s]+")

/** "5.1", "5-1" and "5 1" are the same subchannel; none or not a number = null (listed last). */
private fun channelNumber(item: BaseItemDto): ChannelNumber? {
	val text = item.number?.trim().orEmpty()
	if (text.isEmpty()) return null
	val parts = text.split(CHANNEL_NUMBER_SPLIT).map { it.toLongOrNull() ?: return null }
	return ChannelNumber(parts)
}

/** A title with its sort name and sort value, worked out once (a sort compares each many times). */
private class Keyed<T : Comparable<T>>(val item: BaseItemDto, val name: String, val value: T?)

/**
 * Values first (larger first when [desc]), titles without one last, then A to Z. The name and the
 * value are made once per title, not per comparison: on the 2 GB Sony folding names inside the
 * comparator made a page of 120 open 2 s late.
 */
private fun <T : Comparable<T>> List<BaseItemDto>.sortedByValue(desc: Boolean, get: (BaseItemDto) -> T?): List<BaseItemDto> =
	map { Keyed(it, sortName(it), get(it)) }
		.sortedWith { a, b ->
			val va = a.value
			val vb = b.value
			when {
				(va == null) != (vb == null) -> if (va == null) 1 else -1
				va != null && vb != null && va != vb -> if (desc) vb.compareTo(va) else va.compareTo(vb)
				else -> a.name.compareTo(b.name)
			}
		}
		.map { it.item }

/**
 * Surprise me: an order made from each title's id and [seed], so a live update (a title added or
 * gone) doesn't reshuffle the rest of what's on screen; another seed, another order.
 */
private fun surpriseKey(item: BaseItemDto, seed: Long): Long {
	var x = item.id.mostSignificantBits xor item.id.leastSignificantBits xor (seed * -0x61c8864680b583ebL)
	x = (x xor (x ushr 33)) * -0xae502812aa7333L
	x = (x xor (x ushr 33)) * -0x3b314601e57a13adL
	return x xor (x ushr 33)
}

/**
 * What the page shows: the row's [items], only the not yet watched ones when [notWatched] (films and
 * shows; Jellyfin's Played, which for a show means every episode watched), in [sort] order.
 */
fun favoritePageItems(
	kind: FavoriteRowKind,
	items: List<BaseItemDto>,
	sort: FavoriteSort,
	notWatched: Boolean,
	seed: Long = 1,
): List<BaseItemDto> {
	val offered = sortsFor(kind)
	val by = if (sort in offered) sort else offered.first()
	val list = if (notWatched && offersNotWatched(kind)) items.filter { it.userData?.played != true } else items
	return when (by) {
		FavoriteSort.CHANNEL_NUMBER -> list.sortedByValue(desc = false, ::channelNumber)
		FavoriteSort.A_TO_Z -> list.sortedByValue<String>(desc = false) { null }
		FavoriteSort.NEWEST -> list.sortedByValue(desc = true, ::released)
		FavoriteSort.BEST_RATED -> list.sortedByValue(desc = true) { it.communityRating }
		FavoriteSort.SHORTEST -> list.sortedByValue(desc = false) { it.runTimeTicks?.takeIf { t -> t > 0 } }
		FavoriteSort.SURPRISE -> list.sortedBy { surpriseKey(it, seed) }
	}
}

/** The page's count: "112", or "40 of 112" while "Not watched yet" leaves some out ([of] is the translated pattern). */
fun favoritePageCount(
	shown: Int,
	total: Int,
	number: (Int) -> String = { it.toString() },
	of: (String, String) -> String = { a, b -> "$a of $b" },
): String = if (shown == total) number(total) else of(number(shown), number(total))

/** One item of a UserDataChanged: its id, watched mark and play position. */
data class WatchedMark(val id: String, val played: Boolean, val position: Long)

/**
 * True when a UserDataChanged changes what "Not watched yet" shows, so the page reads the rows
 * again; play-position saves don't (they come every few seconds while something plays
 * elsewhere, and the 2 GB Sony shouldn't reload for them). Films: a shown film's watched mark
 * flipped. Shows: the show's own mark flipped, or an episode was just watched to the end
 * (Jellyfin reports the episode, not the show; a finished episode is played at position 0).
 * [reported] holds the last mark the event stream gave per title: while a reload is still on its
 * way the rows are old, so a title flipped back to its old mark must compare with the newer one.
 */
fun notWatchedChanged(
	kind: FavoriteRowKind,
	rowItems: List<BaseItemDto>,
	marks: List<WatchedMark>,
	reported: Map<String, Boolean> = emptyMap(),
): Boolean {
	if (!offersNotWatched(kind)) return false
	val shown = rowItems.associateBy({ it.id.toString() }, { it.userData?.played == true })
	return marks.any { mark ->
		val played = shown[mark.id]?.let { reported[mark.id] ?: it }
		when {
			played != null -> played != mark.played
			kind == FavoriteRowKind.SHOWS -> mark.played && mark.position == 0L
			else -> false
		}
	}
}
