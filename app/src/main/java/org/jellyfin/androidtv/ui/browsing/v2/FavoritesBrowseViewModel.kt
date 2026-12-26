package org.jellyfin.androidtv.ui.browsing.v2

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.androidtv.preference.LiveTvPreferences
import org.jellyfin.androidtv.ui.livetv.withoutChannelSeparators
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemFilter
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.SortOrder
import timber.log.Timber

data class FavoritesBrowseUiState(
	val isLoading: Boolean = true,
	val rows: List<FavoriteRow> = emptyList(),
	/**
	 * The card to focus because the focused one just went (unstarred elsewhere): its neighbour,
	 * chosen when the rows were swapped, before Compose moves focus somewhere of its own.
	 */
	val refocus: String? = null,
)

/**
 * The "See all" page of one row (#1123): its sort and "Not watched yet" are this visit's only,
 * the next opening starts again at the row's first sort.
 */
data class FavoritePage(
	val kind: FavoriteRowKind,
	val sort: FavoriteSort = sortsFor(kind).first(),
	val notWatched: Boolean = false,
	val seed: Long = 1,
)

class FavoritesBrowseViewModel(
	val api: ApiClient,
	private val liveTvPreferences: LiveTvPreferences,
) : ViewModel() {

	private val _uiState = MutableStateFlow(FavoritesBrowseUiState())
	val uiState: StateFlow<FavoritesBrowseUiState> = _uiState.asStateFlow()

	// The screen's place, kept while a details page or the player is on top (the fragment's view
	// goes, this ViewModel stays): the rows' scroll and the card to focus again.
	val listState = LazyListState()
	private val rowStates = HashMap<FavoriteRowKind, LazyListState>()
	fun rowState(kind: FavoriteRowKind): LazyListState = rowStates.getOrPut(kind) { LazyListState() }
	var lastFocusedId: String? = null
		private set
	var lastFocusedKind: FavoriteRowKind? = null
		private set
	var lastFocusedIndex = 0
		private set

	private val _page = MutableStateFlow<FavoritePage?>(null)
	/** The row opened as a page, null = the rows. Kept while a details page is on top. */
	val page: StateFlow<FavoritePage?> = _page.asStateFlow()
	var pageGridState = LazyGridState()
		private set
	/** The page's last focused title, to come back to it from its details page. */
	var pageFocusedId: String? = null

	fun openPage(kind: FavoriteRowKind) {
		pageGridState = LazyGridState()
		pageFocusedId = null
		_page.value = FavoritePage(kind)
	}

	/** Back to the rows, onto the row's "See all" card. */
	fun closePage() {
		val kind = _page.value?.kind ?: return
		lastFocusedId = seeAllKey(kind)
		lastFocusedKind = kind
		lastFocusedIndex = 0
		_page.value = null
	}

	/** Picking Surprise me again shuffles again. */
	fun setSort(sort: FavoriteSort) {
		val page = _page.value ?: return
		val seed = if (sort == FavoriteSort.SURPRISE) System.nanoTime() else page.seed
		// A fresh grid: the new order starts at its top at once (the old state would keep the old top title's place)
		pageGridState = LazyGridState()
		_page.value = page.copy(sort = sort, seed = seed)
	}

	fun toggleNotWatched() {
		val page = _page.value ?: return
		pageGridState = LazyGridState()
		_page.value = page.copy(notWatched = !page.notWatched)
		// Turning it on reads the watched marks again: one made elsewhere a moment ago counts at once
		if (!page.notWatched) refresh()
	}

	fun setSeeAllFocused(kind: FavoriteRowKind) {
		lastFocusedId = seeAllKey(kind)
		lastFocusedKind = kind
		lastFocusedIndex = 0
	}

	/** The ids shown as favourites, for [favoritesChanged]. */
	var shownIds: Set<String> = emptySet()
		private set

	private var loadJob: Job? = null
	private var started = false

	// The last good read of each source: a failed read keeps what is shown
	private var items = emptyList<BaseItemDto>()
	private var channels = emptyList<BaseItemDto>()

	/** The first load; afterwards (back from a details page) the rows are read again in place. */
	fun initialize() {
		started = true
		refresh()
	}

	fun setFocusedItem(item: BaseItemDto, kind: FavoriteRowKind, index: Int) {
		lastFocusedId = item.id.toString()
		lastFocusedKind = kind
		lastFocusedIndex = index
	}

	/**
	 * Reads every row again (two requests at once) and swaps them in: rows are keyed by item,
	 * so cards that stay keep their place and focus. A read in flight is replaced.
	 */
	fun refresh() {
		if (!started) return
		loadJob?.cancel()
		loadJob = viewModelScope.launch {
			val newItems = async { loadItems() }
			val newChannels = async { loadChannels() }
			newItems.await()?.let { items = it }
			newChannels.await()?.let { channels = it }
			val rows = favoriteRows(items, channels)
			val ids = favoriteIds(rows)
			val focused = lastFocusedId
			// The focused card went: a title unstarred elsewhere, or the "See all" card of a row now 20 or fewer
			val cardGone = focused != null && focused in shownIds && focused !in ids
			val seeAllGone = focused != null && lastFocusedKind != null && focused == seeAllKey(lastFocusedKind!!) &&
				rows.none { it.kind == lastFocusedKind && hasSeeAll(it) }
			val refocus = if (cardGone || seeAllGone) {
				favoriteFocusTarget(rows, focused, lastFocusedKind, lastFocusedIndex)
			} else null
			shownIds = ids
			_uiState.value = FavoritesBrowseUiState(isLoading = false, rows = rows, refocus = refocus)
		}
	}

	/** The favourite films and shows, in one request. */
	private suspend fun loadItems(): List<BaseItemDto>? = try {
		withContext(Dispatchers.IO) {
			api.itemsApi.getItems(
				sortBy = setOf(ItemSortBy.SORT_NAME),
				filters = setOf(ItemFilter.IS_FAVORITE),
				includeItemTypes = setOf(BaseItemKind.MOVIE, BaseItemKind.SERIES),
				recursive = true,
				// SortName: the page's A to Z files "The Batman" under B, as the row and the library do
				fields = ItemRepository.browseFields + ItemFields.TAGS + ItemFields.SORT_NAME,
				imageTypeLimit = 1,
			).content.items
		}
	} catch (err: kotlinx.coroutines.CancellationException) {
		throw err
	} catch (err: Exception) {
		Timber.e(err, "Failed to load favorite items")
		null
	}

	/**
	 * The person's favourite channels, the guide's Favorites (Jellyfin's favourites, in the guide's
	 * order), with what is on now.
	 */
	private suspend fun loadChannels(): List<BaseItemDto>? = try {
		val sortDatePlayed = liveTvPreferences[LiveTvPreferences.channelOrder] == ItemSortBy.DATE_PLAYED.serialName
		withContext(Dispatchers.IO) {
			api.liveTvApi.getLiveTvChannels(
				isFavorite = true,
				addCurrentProgram = true,
				enableUserData = true,
				sortBy = if (sortDatePlayed) setOf(ItemSortBy.DATE_PLAYED) else setOf(ItemSortBy.SORT_NAME),
				sortOrder = if (sortDatePlayed) SortOrder.DESCENDING else SortOrder.ASCENDING,
			).content.items.let(::withoutChannelSeparators)
		}
	} catch (err: kotlinx.coroutines.CancellationException) {
		throw err
	} catch (err: Exception) {
		Timber.e(err, "Failed to load favorite channels")
		null
	}
}
