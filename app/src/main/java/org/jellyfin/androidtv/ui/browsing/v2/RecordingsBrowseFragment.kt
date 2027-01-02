package org.jellyfin.androidtv.ui.browsing.v2

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.data.eventhandling.RecordingChanges
import org.jellyfin.androidtv.ui.base.CircularProgressIndicator
import org.jellyfin.androidtv.ui.base.Icon
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.composable.requestFocusSettled
import org.jellyfin.androidtv.ui.itemdetail.programmeRecordClick
import org.jellyfin.androidtv.ui.itemdetail.v2.resumeStartMs
import org.jellyfin.androidtv.ui.itemhandling.BaseItemDtoBaseRowItem
import org.jellyfin.androidtv.ui.itemhandling.ItemLauncher
import org.jellyfin.androidtv.ui.shared.menu.TvMenus
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.PlaybackLauncher
import org.jellyfin.androidtv.ui.playback.GROWING_LIVE_EDGE_MS
import org.jellyfin.androidtv.ui.playback.isRecordingInProgress
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.androidtv.util.TimeUtils
import org.jellyfin.androidtv.util.Utils
import org.jellyfin.androidtv.util.apiclient.Response
import org.jellyfin.androidtv.util.apiclient.itemImages
import org.jellyfin.androidtv.util.apiclient.parentImages
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.RecordingStatus
import org.jellyfin.sdk.model.api.SeriesTimerInfoDto
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import java.time.LocalDateTime
import org.jellyfin.sdk.model.api.ImageType as JellyfinImageType

/**
 * Recordings (#203): one screen in the guide's style, opened by the guide's Recordings button,
 * with a Recorded | Scheduled | Series switch (Scheduled and Series only for people who may
 * manage recordings).
 * - Recorded: Recording now, Recently recorded, Shows (one card per title, opening its
 *   recordings), Movies, Sports, Other and Needs attention; the header says when the focused
 *   one aired.
 * - Scheduled: what is booked, day by day.
 * - Series: the series set to record.
 * Menu or a long press of OK opens a recording's or a booking's menu. Every part reads again
 * in place when a recording changes anywhere (#202).
 */
class RecordingsBrowseFragment : Fragment() {

	companion object {
		/** Which part opens: a [RecordingsTab] name. */
		const val EXTRA_TAB = "RecordingsTab"
	}

	private val viewModel: RecordingsBrowseViewModel by viewModel()
	private val scheduleViewModel: ScheduleBrowseViewModel by viewModel()
	private val seriesViewModel: SeriesRecordingsBrowseViewModel by viewModel()
	private val navigationRepository: NavigationRepository by inject()
	private val itemLauncher: ItemLauncher by inject()
	private val userRepository: UserRepository by inject()
	private val playbackHelper: PlaybackHelper by inject()
	private val playbackLauncher: PlaybackLauncher by inject()
	private val userPreferences: UserPreferences by inject()

	private val canManage: Boolean get() = Utils.canManageRecordings(userRepository.currentUser.value)

	/** OK's question on a recording still recording (its item read again). */
	private var recordingNowChoice by mutableStateOf<BaseItemDto?>(null)

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View = ComposeView(requireContext()).apply {
		layoutParams = ViewGroup.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT,
			ViewGroup.LayoutParams.MATCH_PARENT,
		)
		setContent { JellyfinTheme { RecordingsContent() } }
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		val manage = canManage
		viewModel.initialize()
		if (manage) {
			scheduleViewModel.initialize()
			seriesViewModel.initialize()
		}
		// A recording set or cancelled anywhere (Tentacle's teams and rules too): read again in place.
		viewLifecycleOwner.lifecycleScope.launch {
			viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
				RecordingChanges.changes.collectLatest {
					delay(800)
					viewModel.refresh()
					if (manage) {
						scheduleViewModel.refresh()
						seriesViewModel.refresh()
					}
				}
			}
		}
	}

	@Composable
	private fun RecordingsContent() {
		val manage = remember { canManage }
		val tabs = remember(manage) { recordingsTabs(manage) }
		var tab by rememberSaveable { mutableStateOf(openingRecordingsTab(arguments?.getString(EXTRA_TAB), manage)) }
		val uiState by viewModel.uiState.collectAsState()
		val scheduleState by scheduleViewModel.uiState.collectAsState()
		val seriesState by seriesViewModel.uiState.collectAsState()
		val format = rememberRecordingFormat()
		var recordingSheet by remember { mutableStateOf<BaseItemDto?>(null) }
		var scheduleSheet by remember { mutableStateOf<ScheduleEntry?>(null) }
		val menuScope = rememberCoroutineScope()
		val openRecordingMenu: (BaseItemDto) -> Unit = { item ->
			menuScope.launch { recordingSheet = viewModel.forMenu(item) }
		}

		// Each part keeps its place while another is shown.
		val recordedList = rememberLazyListState()
		val scheduledList = rememberLazyListState()
		val chipFocus = remember { FocusRequester() }
		val contentFocus = remember { FocusRequester() }
		var returnToShow by remember { mutableStateOf(viewModel.uiState.value.openShow) }
		var contentHasFocus by remember { mutableStateOf(false) }
		var chipHasFocus by remember { mutableStateOf(false) }
		// One per Recorded card ("<row>:<id>", "show:<title>"; a recording can be in two rows), so
		// Down from the top bar returns to the card Back left, as in the guide and Favorites
		val recordedCardFocus = remember { HashMap<String, FocusRequester>() }
		val focusLastRecordedCard: () -> Boolean = {
			val requester = viewModel.lastCard?.let { recordedCardFocus[it] }
			requester != null && runCatching { requester.requestFocus(FocusDirection.Enter) }.getOrDefault(false)
		}
		// The same for the rows of Scheduled and the cards of Series
		val placeFocus = remember { RecordingsTab.entries.associateWith { HashMap<String, FocusRequester>() } }
		val focusLastPlace: () -> Boolean = {
			val requester = viewModel.lastPlace[tab]?.let { placeFocus.getValue(tab)[it.id] }
			requester != null && runCatching { requester.requestFocus(FocusDirection.Enter) }.getOrDefault(false)
		}

		val loading = when (tab) {
			RecordingsTab.RECORDED -> uiState.isLoading
			RecordingsTab.SCHEDULED -> scheduleState.isLoading
			RecordingsTab.SERIES -> seriesState.isLoading
		}

		// Back on a card or a row: the switch first, as the guide's Back goes to its top row (a
		// show's page goes back to the rows first, below); Back on the switch leaves.
		BackHandler(enabled = contentHasFocus && uiState.openShow == null) {
			runCatching { chipFocus.requestFocus() }
		}

		Column(
			modifier = Modifier
				.fillMaxSize()
				.background(GuideBackground),
		) {
			RecordingsTopBar(
				tabs = tabs,
				selected = tab,
				counts = mapOf(
					RecordingsTab.RECORDED to uiState.groups.groupedCount.takeUnless { uiState.isLoading },
					RecordingsTab.SCHEDULED to scheduleState.days.sumOf { it.entries.size }.takeUnless { scheduleState.isLoading },
					RecordingsTab.SERIES to seriesState.seriesTimers.size.takeUnless { seriesState.isLoading },
				),
				onSelect = { tab = it },
				onHome = { navigationRepository.navigate(Destinations.home) },
				selectedChipFocus = chipFocus,
				modifier = Modifier
					.onFocusChanged { chipHasFocus = it.hasFocus }
					.onPreviewKeyEvent { event ->
						event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown &&
							(if (tab == RecordingsTab.RECORDED) uiState.openShow == null && focusLastRecordedCard() else focusLastPlace())
					},
			)

			when (tab) {
				RecordingsTab.RECORDED -> RecordingHeader(format)
				RecordingsTab.SERIES -> SeriesHeader()
				RecordingsTab.SCHEDULED -> Spacer(modifier = Modifier.height(12.dp))
			}

			Box(
				modifier = Modifier
					.weight(1f)
					.fillMaxWidth()
					.onFocusChanged { contentHasFocus = it.hasFocus },
			) {
				if (loading) {
					CircularProgressIndicator(
						modifier = Modifier.size(48.dp).align(Alignment.Center),
						color = GuideAccent,
					)
				} else when (tab) {
					RecordingsTab.RECORDED -> {
						val openShow = uiState.openShow?.let { title -> uiState.groups.shows.firstOrNull { it.title == title } }
						if (openShow != null) {
							BackHandler { viewModel.openShow(null) }
							ShowPage(show = openShow, uiState = uiState, format = format, firstFocus = contentFocus, hasFocus = { contentHasFocus }, onMenu = openRecordingMenu)
						} else {
							RecordedRows(
								uiState = uiState,
								format = format,
								listState = recordedList,
								firstFocus = contentFocus,
								cardFocus = recordedCardFocus,
								hasFocus = { contentHasFocus },
								onCardFocused = { card, index ->
									viewModel.lastCard = card
									viewModel.lastCardIndex = index
								},
								returnToShow = returnToShow,
								onShowFocusReturned = { returnToShow = null },
								onOpenShow = { title ->
									returnToShow = title
									viewModel.openShow(title)
								},
								onMenu = openRecordingMenu,
							)
						}
					}
					RecordingsTab.SCHEDULED -> ScheduledAgenda(
						days = scheduleState.days,
						listState = scheduledList,
						firstFocus = contentFocus,
						rowFocus = placeFocus.getValue(RecordingsTab.SCHEDULED),
						place = viewModel.lastPlace[RecordingsTab.SCHEDULED],
						onPlace = { viewModel.lastPlace[RecordingsTab.SCHEDULED] = it },
						hasFocus = { contentHasFocus },
						onOpen = { launchItem(it.item) },
						onMenu = { scheduleSheet = it },
					)
					RecordingsTab.SERIES -> SeriesRows(timers = seriesState.seriesTimers, firstFocus = contentFocus, cardFocus = placeFocus.getValue(RecordingsTab.SERIES))
				}
			}
		}

		// Opening: the first card or row of the part shown, else its chip (nothing in it yet).
		var placedFocus by remember { mutableStateOf(false) }
		LaunchedEffect(loading) {
			if (loading || placedFocus) return@LaunchedEffect
			placedFocus = true
			// Settled: while the ComposeView doesn't hold Android focus yet, one request gets lost.
			contentFocus.requestFocusSettled(isFocused = { contentHasFocus })
			if (!contentHasFocus) chipFocus.requestFocusSettled(isFocused = { chipHasFocus })
		}

		recordingSheet?.let { item ->
			RecordedActionSheet(item = item, format = format, onDismiss = { recordingSheet = null })
		}
		recordingNowChoice?.let { item ->
			val context = LocalContext.current
			RecordingActionSheet(
				title = item.name.orEmpty(),
				actions = recordingNowActions(context, item),
				onDismiss = { recordingNowChoice = null },
			)
		}
		scheduleSheet?.let { entry ->
			ScheduleActionSheet(entry = entry, onDismiss = { scheduleSheet = null })
		}
	}

	// Recorded

	/** The focused card's header: name, when (date, start–end, channel), genre and state. */
	@Composable
	private fun RecordingHeader(format: RecordingFormat) {
		val focus by viewModel.focusedItem.collectAsState()
		val headerPx = rememberCardPx(160, 90)
		when (val f = focus) {
			null -> GuideStyleHeader(imageUrl = null, title = "", timeLine = "", detail = null)
			is RecordingFocus.Show -> GuideStyleHeader(
				imageUrl = remember(f.show.newest.id, headerPx) { getRecordingImageUrl(f.show.newest, headerPx) },
				title = f.show.title,
				timeLine = listOfNotNull(
					pluralStringResource(R.plurals.lbl_show_recordings, f.show.items.size, f.show.items.size),
					recordingAirStart(f.show.newest)?.let { stringResource(R.string.lbl_show_newest, format.day(it)) },
				).joinToString(" · "),
				detail = f.show.newest.genres?.firstOrNull(),
			)
			is RecordingFocus.Recording -> GuideStyleHeader(
				imageUrl = remember(f.item.id, headerPx) { getRecordingImageUrl(f.item, headerPx) },
				title = f.item.name.orEmpty(),
				timeLine = recordingWhenLine(f.item, f.recordingNow, format),
				detail = listOfNotNull(
					f.item.genres?.firstOrNull(),
					recordingStateLabel(f.item, f.recordingNow != null),
				).joinToString(" · "),
				detailColor = if (f.recordingNow != null) RecordingRed else GuideTextMuted,
			)
		}
	}

	/** "Fri 23 Oct · 7:55 PM – 11:34 PM · TSN 2" (recordings carry a channel only while recording). */
	@Composable
	private fun recordingWhenLine(item: BaseItemDto, now: RecordingNowInfo?, format: RecordingFormat): String {
		val parts = mutableListOf<String>()
		if (now != null) {
			now.since?.let {
				parts += format.day(it)
				parts += stringResource(R.string.lbl_recording_since, format.time(it))
			}
		} else {
			val span = recordingSpan(item)
			val aired = recordingAirStart(item)
			when {
				span != null -> {
					parts += format.day(aired ?: span.first)
					parts += format.span(span.first, span.second)
				}
				aired != null -> {
					parts += format.day(aired)
					parts += format.time(aired)
				}
			}
		}
		(now?.channelName ?: item.channelName)?.takeIf { it.isNotBlank() }?.let { parts += it }
		return parts.joinToString(" · ")
	}

	@Composable
	private fun recordingStateLabel(item: BaseItemDto, recordingNow: Boolean): String {
		val resume = recordingResumeTicks(item)
		return when {
			recordingNow -> stringResource(R.string.lbl_recording_now)
			isRecordingTooShort(item) -> stringResource(R.string.lbl_recording_under_a_minute)
			item.userData?.played == true -> stringResource(R.string.lbl_watched)
			resume != null -> stringResource(R.string.lbl_recording_watched_to, TimeUtils.formatMillis(resume / 10_000))
			else -> stringResource(R.string.lbl_recording_new)
		}
	}

	/** Line 2 of a card: "Fri 23 Oct · TSN 2", or the air time when the channel isn't known. */
	private fun cardLine2(item: BaseItemDto, now: RecordingNowInfo?, format: RecordingFormat, since: (String) -> String): String {
		val channel = (now?.channelName ?: item.channelName)?.takeIf { it.isNotBlank() }
		if (now != null) return listOfNotNull(now.since?.let { since(format.time(it)) }, channel).joinToString(" · ")
		val aired = recordingAirStart(item) ?: return channel.orEmpty()
		return listOf(format.day(aired), channel ?: format.time(aired)).joinToString(" · ")
	}

	@Composable
	private fun RecordedRows(
		uiState: RecordingsBrowseUiState,
		format: RecordingFormat,
		listState: LazyListState,
		firstFocus: FocusRequester,
		cardFocus: HashMap<String, FocusRequester>,
		hasFocus: () -> Boolean,
		onCardFocused: (String, Int) -> Unit,
		returnToShow: String?,
		onShowFocusReturned: () -> Unit,
		onOpenShow: (String) -> Unit,
		onMenu: (BaseItemDto) -> Unit,
	) {
		val groups = uiState.groups
		val rows = listOf(
			Triple("recordingNow", R.string.lbl_recording_now, groups.recordingNow),
			Triple("recentlyRecorded", R.string.lbl_recently_recorded, groups.recentlyRecorded),
			Triple("shows", R.string.lbl_shows, null),
			Triple("movies", R.string.lbl_movies, groups.movies),
			Triple("sports", R.string.lbl_sports, groups.sports),
			Triple("other", R.string.lbl_other, groups.other),
			Triple("needsAttention", R.string.lbl_needs_attention, groups.needsAttention),
		)
		val cards = rows.map { (key, _, items) -> if (key == "shows") "show" to groups.shows.map { "show:" + it.title } else key to items.orEmpty().map { "$key:${it.id}" } }
			.filter { it.second.isNotEmpty() }
		// The opening focus: the card the person left (Back from a recording's page or the player), else the first one
		val openOn = remember { recordingCardToFocus(cards, viewModel.lastCard, viewModel.lastCardIndex) }
		val openOnRow = remember { cards.indexOfFirst { openOn in it.second } }
		LaunchedEffect(Unit) {
			if (openOnRow > 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == openOnRow }) listState.scrollToItem(openOnRow)
		}
		FocusNextWhenGone(
			ids = cards.flatMap { it.second },
			focused = { viewModel.lastCard },
			hasFocus = hasFocus,
			next = { recordingCardToFocus(cards, viewModel.lastCard, viewModel.lastCardIndex) },
			requester = { cardFocus[it] },
			show = { card ->
				val row = cards.indexOfFirst { card in it.second }
				if (row >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == row }) listState.scrollToItem(row)
			},
		)

		LazyColumn(
			state = listState,
			modifier = Modifier.fillMaxSize(),
			contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
		) {
			if (groups.groupedCount == 0) {
				item(key = "empty") { EmptyLine(stringResource(R.string.lbl_no_recordings)) }
			}

			for ((key, titleRes, items) in rows) {
				if (key == "shows") {
					if (groups.shows.isEmpty()) continue
					item(key = key) {
						RowTitle(stringResource(titleRes))
						LazyRow(
							state = rememberLazyListState(groups.shows.indexOfFirst { "show:" + it.title == openOn }.coerceAtLeast(0)),
							horizontalArrangement = Arrangement.spacedBy(13.dp),
							contentPadding = PaddingValues(horizontal = 60.dp),
						) {
							items(groups.shows, key = { "show:" + it.title }, contentType = { "showCard" }) { show ->
								val focusBack = if (show.title == returnToShow) remember { FocusRequester() } else null
								if (focusBack != null) LaunchedEffect(Unit) {
									runCatching { focusBack.requestFocus() }
									onShowFocusReturned()
								}
								val cardKey = "show:" + show.title
								ShowCard(
									show = show,
									format = format,
									modifier = Modifier
										.focusRequester(cardFocus.getOrPut(cardKey) { FocusRequester() })
										.then(
											when {
												focusBack != null -> Modifier.focusRequester(focusBack)
												cardKey == openOn -> Modifier.focusRequester(firstFocus)
												else -> Modifier
											}
										),
									onClick = { onOpenShow(show.title) },
									onFocused = {
										onCardFocused(cardKey, groups.shows.indexOf(show))
										viewModel.setFocused(RecordingFocus.Show(show))
									},
								)
							}
						}
					}
					continue
				}
				if (items.isNullOrEmpty()) continue
				item(key = key) {
					RowTitle(stringResource(titleRes))
					LazyRow(
						state = rememberLazyListState(items.indexOfFirst { "$key:${it.id}" == openOn }.coerceAtLeast(0)),
						horizontalArrangement = Arrangement.spacedBy(13.dp),
						contentPadding = PaddingValues(horizontal = 60.dp),
					) {
						items(items, key = { it.id }, contentType = { "recordingCard" }) { item ->
							val now = uiState.recordingNow[item.id]
							val cardKey = "$key:${item.id}"
							RecordingCard(
								item = item,
								recordingNow = now,
								format = format,
								onClick = { openRecording(item, now) },
								onMenu = { onMenu(item) },
								onFocused = {
									onCardFocused(cardKey, items.indexOf(item))
									viewModel.setFocused(RecordingFocus.Recording(item, now))
								},
								modifier = Modifier
									.focusRequester(cardFocus.getOrPut(cardKey) { FocusRequester() })
									.then(if (cardKey == openOn) Modifier.focusRequester(firstFocus) else Modifier),
							)
						}
					}
				}
			}
		}
	}

	@Composable
	private fun RowTitle(title: String) {
		Text(
			text = title,
			fontSize = 15.sp,
			fontWeight = FontWeight.Bold,
			color = Color.White,
			modifier = Modifier.padding(start = 60.dp, top = 8.dp, bottom = 7.dp),
		)
	}

	/** A show's recordings, newest first, in place of the rows; Back returns to the rows. */
	@Composable
	private fun ShowPage(
		show: RecordedShow,
		uiState: RecordingsBrowseUiState,
		format: RecordingFormat,
		firstFocus: FocusRequester,
		hasFocus: () -> Boolean,
		onMenu: (BaseItemDto) -> Unit,
	) {
		// The recording the person left, else the newest
		val openOn = remember(show.title) { show.items.indexOfFirst { it.id == viewModel.lastShowItem }.coerceAtLeast(0) }
		val openOnId = remember(show.title) { show.items[openOn].id }
		val cardFocus = remember(show.title) { HashMap<String, FocusRequester>() }
		val place = remember(show.title) { mutableStateOf<RecordingsPlace?>(null) }
		val ids = show.items.map { it.id.toString() }
		FocusNextWhenGone(
			ids = ids,
			focused = { place.value?.id },
			hasFocus = hasFocus,
			next = { placeToFocus(ids, place.value) },
			requester = { cardFocus[it] },
		)
		Column(modifier = Modifier.fillMaxWidth()) {
			RowTitle(show.title + " · " + pluralStringResource(R.plurals.lbl_show_recordings, show.items.size, show.items.size))
			LazyVerticalGrid(
				state = rememberLazyGridState(openOn),
				columns = GridCells.Adaptive(200.dp),
				horizontalArrangement = Arrangement.spacedBy(13.dp),
				verticalArrangement = Arrangement.spacedBy(15.dp),
				contentPadding = PaddingValues(start = 60.dp, end = 60.dp, top = 4.dp, bottom = 24.dp),
				modifier = Modifier.fillMaxHeight(),
			) {
				items(show.items, key = { it.id }, contentType = { "recordingCard" }) { item ->
					val now = uiState.recordingNow[item.id]
					RecordingCard(
						item = item,
						recordingNow = now,
						format = format,
						onClick = { openRecording(item, now) },
						onMenu = { onMenu(item) },
						onFocused = {
							viewModel.lastShowItem = item.id
							place.value = RecordingsPlace(item.id.toString(), show.items.indexOf(item))
							viewModel.setFocused(RecordingFocus.Recording(item, now))
						},
						modifier = Modifier
							.focusRequester(cardFocus.getOrPut(item.id.toString()) { FocusRequester() })
							.then(if (item.id == openOnId) Modifier.focusRequester(firstFocus) else Modifier),
					)
				}
			}
		}
		LaunchedEffect(show.title) {
			runCatching { firstFocus.requestFocus() }
		}
	}

	@Composable
	private fun RecordingCard(
		item: BaseItemDto,
		recordingNow: RecordingNowInfo?,
		format: RecordingFormat,
		onClick: () -> Unit,
		onMenu: () -> Unit,
		onFocused: () -> Unit,
		modifier: Modifier = Modifier,
	) {
		val context = LocalContext.current
		val subtitle = remember(item, recordingNow, format) {
			cardLine2(item, recordingNow, format) { context.getString(R.string.lbl_recording_since, it) }
		}
		GuideCardFrame(
			width = CARD_WIDTH,
			height = CARD_HEIGHT,
			onClick = onClick,
			onMenu = onMenu,
			onFocused = onFocused,
			title = item.name.orEmpty(),
			subtitle = subtitle,
			modifier = modifier,
		) {
			CardImage(item)
			if (recordingNow != null) {
				RecChip(modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
			}
			val resume = recordingResumeTicks(item)
			val runtime = item.runTimeTicks
			val progress = if (resume != null && runtime != null && runtime > 0) (resume.toFloat() / runtime).coerceIn(0.02f, 1f) else null
			if (progress != null) {
				Box(
					modifier = Modifier
						.align(Alignment.BottomStart)
						.fillMaxWidth(progress)
						.height(3.dp)
						.background(GuideAccent),
				)
			}
		}
	}

	/** One card per show: its newest recording's picture, the count, and when the newest aired. */
	@Composable
	private fun ShowCard(
		show: RecordedShow,
		format: RecordingFormat,
		onClick: () -> Unit,
		onFocused: () -> Unit,
		modifier: Modifier = Modifier,
	) {
		val newest = recordingAirStart(show.newest)
		GuideCardFrame(
			width = CARD_WIDTH,
			height = CARD_HEIGHT,
			onClick = onClick,
			onMenu = null,
			onFocused = onFocused,
			title = show.title,
			subtitle = listOfNotNull(
				pluralStringResource(R.plurals.lbl_show_recordings, show.items.size, show.items.size),
				newest?.let { stringResource(R.string.lbl_show_newest, format.day(it)) },
			).joinToString(" · "),
			modifier = modifier,
		) {
			CardImage(show.newest)
			Box(
				modifier = Modifier
					.align(Alignment.TopEnd)
					.padding(6.dp)
					.clip(RoundedCornerShape(3.dp))
					.background(Color.Black.copy(alpha = 0.55f))
					.padding(horizontal = 6.dp, vertical = 2.dp),
			) {
				Text(text = show.items.size.toString(), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
			}
		}
	}

	/** The item's Thumb (16:9, made by Tentacle), else its Primary, else today's placeholder. */
	@Composable
	private fun CardImage(item: BaseItemDto) {
		val px = rememberCardPx(CARD_WIDTH, CARD_HEIGHT)
		val imageUrl = remember(item.id, item.imageTags, px) { getRecordingImageUrl(item, px) }
		if (imageUrl != null) {
			AsyncImage(
				model = imageUrl,
				contentDescription = item.name,
				modifier = Modifier.fillMaxSize(),
				contentScale = ContentScale.Crop,
			)
		} else {
			PlaceholderArt(R.drawable.ic_record)
		}
	}

	@Composable
	private fun PlaceholderArt(iconRes: Int) {
		Box(
			modifier = Modifier.fillMaxSize(),
			contentAlignment = Alignment.Center,
		) {
			Icon(
				imageVector = ImageVector.vectorResource(iconRes),
				contentDescription = null,
				modifier = Modifier.size(44.dp),
				tint = Color.White.copy(alpha = 0.2f),
			)
		}
	}

	/** Resume, Play from beginning, Mark watched, Delete recording… (when allowed), Details. */
	@Composable
	private fun RecordedActionSheet(item: BaseItemDto, format: RecordingFormat, onDismiss: () -> Unit) {
		val context = LocalContext.current
		val resume = recordingResumeTicks(item)
		val played = item.userData?.played == true
		val now = viewModel.uiState.value.recordingNow[item.id]
		val actions = buildList {
			if (now != null) {
				// Still recording: its file, at the live end, the saved position or 0:00 (#239)
				addAll(recordingNowActions(context, item))
			} else if (resume != null) {
				val startMs = resumeMs(item)
				add(SheetAction(context.getString(R.string.lbl_resume_from, TimeUtils.formatMillis(startMs.toLong()))) { play(item, startMs) })
				add(SheetAction(context.getString(R.string.lbl_from_beginning)) { play(item, 0) })
			} else {
				add(SheetAction(context.getString(R.string.lbl_play)) { play(item, 0) })
			}
			add(SheetAction(context.getString(if (played) R.string.lbl_mark_unwatched else R.string.lbl_mark_watched)) {
				viewModel.setPlayed(item, !played) { ok ->
					if (!ok) Toast.makeText(context, R.string.msg_unable_to_update, Toast.LENGTH_LONG).show()
				}
			})
			if (canOfferRecordingDelete(item)) {
				add(SheetAction(context.getString(R.string.lbl_delete_recording)) { confirmDelete(item, format) })
			}
			add(SheetAction(context.getString(R.string.lbl_details)) { launchItem(item) })
		}
		RecordingActionSheet(title = item.name.orEmpty(), actions = actions, onDismiss = onDismiss)
	}

	/** Always asks first; one recording at a time. */
	private fun confirmDelete(item: BaseItemDto, format: RecordingFormat) {
		val context = requireContext()
		val label = listOfNotNull(item.name, recordingAirStart(item)?.let { format.day(it) }).joinToString(" · ")
		TvMenus.confirm(
			activity = requireActivity(),
			message = getString(R.string.msg_delete_recording_title),
			detail = getString(R.string.msg_delete_recording, label),
			confirmLabel = getString(R.string.lbl_delete),
			cancelLabel = getString(R.string.lbl_cancel),
		) {
			val appContext = context.applicationContext
			viewModel.delete(item) { ok ->
				Toast.makeText(
					appContext,
					if (ok) appContext.getString(R.string.item_deleted, item.name.orEmpty()) else appContext.getString(R.string.msg_unable_to_delete_recording),
					Toast.LENGTH_LONG,
				).show()
			}
		}
	}

	/** OK on a recording card ([recordingOk]). */
	private fun openRecording(item: BaseItemDto, now: RecordingNowInfo?) {
		when (recordingOk(now)) {
			RecordingOk.CHOOSE -> lifecycleScope.launch {
				// Read again: the saved position for Resume, and whether it still records
				val fresh = viewModel.forMenu(item)
				if (isRecordingInProgress(fresh) && now != null) {
					recordingNowChoice = fresh
				} else {
					launchItem(fresh)
				}
			}
			RecordingOk.OPEN -> launchItem(item)
		}
	}

	/** Watch live, Resume from …, Play from start ([recordingNowChoices]) as menu entries. */
	private fun recordingNowActions(context: Context, item: BaseItemDto): List<SheetAction> {
		return recordingNowChoices(recordingResumeTicks(item)).map { choice ->
			val label = when (choice) {
				RecordingNowChoice.WATCH_LIVE -> context.getString(R.string.lbl_watch_live)
				RecordingNowChoice.RESUME -> context.getString(R.string.lbl_resume_from, TimeUtils.formatMillis(resumeMs(item).toLong()))
				RecordingNowChoice.FROM_START -> context.getString(R.string.lbl_play_from_start)
			}
			SheetAction(label) { recordingNowAction(item, choice) }
		}
	}

	/** The player plays the growing file (GrowingRecording.kt): seekable in the part recorded. */
	private fun recordingNowAction(item: BaseItemDto, choice: RecordingNowChoice) {
		when (choice) {
			RecordingNowChoice.WATCH_LIVE -> play(item, GROWING_LIVE_EDGE_MS.toInt())
			RecordingNowChoice.RESUME -> play(item, resumeMs(item))
			RecordingNowChoice.FROM_START -> play(item, 0)
		}
	}

	/** The saved position less the resume preroll, as Resume on a finished recording. */
	private fun resumeMs(item: BaseItemDto): Int {
		val prerollSeconds = userPreferences[UserPreferences.resumeSubtractDuration].toIntOrNull() ?: 0
		return resumeStartMs(item, prerollSeconds)
	}

	/** Plays [item] from [positionMs] (0 is the user's own "from the beginning"). */
	private fun play(item: BaseItemDto, positionMs: Int) {
		playbackHelper.getItemsToPlay(
			requireContext(),
			item,
			false,
			false,
			object : Response<List<BaseItemDto>>(lifecycle) {
				override fun onResponse(response: List<BaseItemDto>) {
					if (!isActive || response.isEmpty()) return
					playbackLauncher.launch(requireContext(), response, positionMs, false, 0, false)
				}
			},
		)
	}

	// Scheduled

	/** Programme details, Cancel this recording… and Cancel series… (for people who may manage recordings). */
	@Composable
	private fun ScheduleActionSheet(entry: ScheduleEntry, onDismiss: () -> Unit) {
		val context = LocalContext.current
		val actions = buildList {
			add(SheetAction(context.getString(R.string.lbl_programme_details)) { launchItem(entry.item) })
			if (canManage && entry.timerId != null) {
				add(SheetAction(
					label = context.getString(R.string.lbl_cancel_this_recording),
					hint = if (entry.isSeries) context.getString(R.string.hint_cancel_this_recording_series) else null,
				) { confirmCancel(entry) })
			}
			if (canManage && entry.seriesTimerId != null) {
				add(SheetAction(
					label = context.getString(R.string.lbl_cancel_series_ellipsis),
					hint = context.getString(R.string.hint_cancel_series),
				) { confirmCancelSeries(entry) })
			}
		}
		RecordingActionSheet(title = entry.name, actions = actions, onDismiss = onDismiss)
	}

	/** #202's wording: "Cancel this recording?", or that cancelling stops a recording in progress. */
	private fun confirmCancel(entry: ScheduleEntry) {
		val start = if (entry.status == RecordingStatus.IN_PROGRESS) LocalDateTime.MIN else entry.start
		programmeRecordClick(
			timerId = entry.timerId,
			startDate = start,
			now = LocalDateTime.now(),
			book = {},
			confirm = { message, onYes ->
				TvMenus.confirm(
					activity = requireActivity(),
					message = getString(message),
					confirmLabel = getString(R.string.lbl_cancel_recording),
					cancelLabel = getString(R.string.lbl_keep_it),
					onConfirm = onYes,
				)
			},
			cancel = { timerId -> scheduleViewModel.cancel(timerId, null, ::cancelled) },
		)
	}

	private fun confirmCancelSeries(entry: ScheduleEntry) {
		TvMenus.confirm(
			activity = requireActivity(),
			message = getString(R.string.msg_cancel_entire_series),
			confirmLabel = getString(R.string.lbl_cancel_series),
			cancelLabel = getString(R.string.lbl_keep_it),
		) { scheduleViewModel.cancel(null, entry.seriesTimerId, ::cancelled) }
	}

	private fun cancelled(ok: Boolean) {
		val context = context ?: return
		Toast.makeText(context, if (ok) R.string.msg_recording_cancelled else R.string.msg_unable_to_cancel, Toast.LENGTH_SHORT).show()
	}

	// Series

	@Composable
	private fun SeriesHeader() {
		val timer by seriesViewModel.focusedTimer.collectAsState()
		GuideStyleHeader(
			imageUrl = null,
			title = timer?.name.orEmpty(),
			timeLine = timer?.let { seriesTimerLine(it) }.orEmpty(),
			detail = null,
		)
	}

	@Composable
	private fun SeriesRows(timers: List<SeriesTimerInfoDto>, firstFocus: FocusRequester, cardFocus: HashMap<String, FocusRequester>) {
		// Timers without an id (none expected) are kept, keyed by position.
		val distinct = remember(timers) { timers.distinctBy { it.id ?: it } }
		val ids = distinct.mapIndexed { index, timer -> timer.id ?: "timer-index-$index" }
		// Opens on the one the person left (Back from its page), as Recorded does
		val openOn = remember { placeToFocus(ids, viewModel.lastPlace[RecordingsTab.SERIES]) }
		LazyColumn(
			modifier = Modifier.fillMaxSize(),
			contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
		) {
			if (distinct.isEmpty()) {
				item(key = "empty") { EmptyLine(stringResource(R.string.lbl_no_series_recordings)) }
				return@LazyColumn
			}
			item(key = "series") {
				RowTitle(stringResource(R.string.lbl_series_recordings))
				LazyRow(
					state = rememberLazyListState(ids.indexOf(openOn).coerceAtLeast(0)),
					horizontalArrangement = Arrangement.spacedBy(13.dp),
					contentPadding = PaddingValues(horizontal = 60.dp),
				) {
					items(
						count = distinct.size,
						key = { index -> ids[index] },
						contentType = { "seriesTimerCard" },
					) { index ->
						val timer = distinct[index]
						GuideCardFrame(
							width = CARD_WIDTH,
							height = CARD_HEIGHT,
							onClick = { launchSeriesTimer(timer) },
							onMenu = null,
							onFocused = {
								viewModel.lastPlace[RecordingsTab.SERIES] = RecordingsPlace(ids[index], index)
								seriesViewModel.setFocusedTimer(timer)
							},
							title = timer.name.orEmpty(),
							subtitle = seriesTimerLine(timer),
							modifier = Modifier
								.focusRequester(cardFocus.getOrPut(ids[index]) { FocusRequester() })
								.then(if (ids[index] == openOn) Modifier.focusRequester(firstFocus) else Modifier),
						) {
							PlaceholderArt(R.drawable.ic_record_series)
						}
					}
				}
			}
		}
	}

	/** "TSN 2 · Daily", or "All channels". */
	private fun seriesTimerLine(timer: SeriesTimerInfoDto): String {
		val channel = if (timer.recordAnyChannel == true) getString(R.string.all_channels) else timer.channelName
		return listOfNotNull(channel?.takeIf { it.isNotBlank() }, timer.dayPattern?.toString()).joinToString(" · ")
	}

	private fun launchSeriesTimer(timer: SeriesTimerInfoDto) {
		val id = timer.id?.toUUIDOrNull() ?: return
		navigationRepository.navigate(Destinations.seriesTimerDetails(id, timer))
	}

	// Shared

	private fun getRecordingImageUrl(item: BaseItemDto, px: CardPx): String? {
		val image = item.itemImages[JellyfinImageType.THUMB]
			?: item.itemImages[JellyfinImageType.PRIMARY]
			?: item.parentImages[JellyfinImageType.THUMB]
			?: item.parentImages[JellyfinImageType.PRIMARY]
			?: return null
		return image.getCardUrl(viewModel.api, px.width, px.height)
	}

	private fun launchItem(item: BaseItemDto) {
		itemLauncher.launch(BaseItemDtoBaseRowItem(item), null, requireContext())
	}
}

private const val CARD_WIDTH = 200
private const val CARD_HEIGHT = 112

