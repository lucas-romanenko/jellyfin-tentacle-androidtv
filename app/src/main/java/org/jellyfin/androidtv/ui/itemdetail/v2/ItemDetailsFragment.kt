package org.jellyfin.androidtv.ui.itemdetail.v2

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import coil3.compose.AsyncImage
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.model.DataRefreshService
import org.jellyfin.androidtv.data.repository.DiscoverDetail
import org.jellyfin.androidtv.data.repository.DeleteOutcome
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.androidtv.data.repository.deleteOutcomeMessage
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.UserSettingPreferences
import org.jellyfin.androidtv.preference.constant.NavbarPosition
import org.jellyfin.androidtv.ui.base.CircularProgressIndicator
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.browsing.composable.inforow.InfoRowColors
import org.jellyfin.androidtv.ui.browsing.composable.inforow.InfoRowMultipleRatings
import org.jellyfin.androidtv.ui.home.mediabar.TrailerResolver
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.MediaManager
import org.jellyfin.androidtv.ui.playback.PlaybackLauncher
import org.jellyfin.androidtv.ui.playback.PrePlaybackTrackSelector
import org.jellyfin.androidtv.ui.playback.ThemeMusicPlayer
import org.jellyfin.androidtv.ui.playlist.showAddToPlaylistDialog
import org.jellyfin.androidtv.ui.shared.toolbar.LeftSidebarNavigation
import org.jellyfin.androidtv.ui.shared.toolbar.Navbar
import org.jellyfin.androidtv.ui.shared.toolbar.NavbarActiveButton
import org.jellyfin.androidtv.util.BitmapBlur
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.androidtv.util.TimeUtils
import org.jellyfin.androidtv.util.Utils
import org.jellyfin.androidtv.util.appScope
import androidx.compose.ui.window.Dialog
import org.jellyfin.androidtv.ui.discover.EpisodePickerContent
import org.jellyfin.androidtv.ui.discover.EpisodePickerMode
import org.jellyfin.androidtv.util.apiclient.Response
import org.jellyfin.androidtv.util.apiclient.getLogoImage
import org.jellyfin.androidtv.util.apiclient.getUrl
import org.jellyfin.androidtv.util.apiclient.itemBackdropImages
import org.jellyfin.androidtv.util.apiclient.itemImages
import org.jellyfin.androidtv.util.apiclient.parentBackdropImages
import org.jellyfin.androidtv.util.apiclient.seriesPrimaryImage
import org.jellyfin.androidtv.util.sdk.TrailerUtils.getExternalTrailerIntent
import org.jellyfin.androidtv.util.sdk.TrailerUtils.hasPlayableTrailers
import org.jellyfin.androidtv.util.sdk.compat.canResume
import org.jellyfin.androidtv.util.sdk.hasTentacleLabel
import org.jellyfin.androidtv.util.sdk.tentacleLabel
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.androidtv.ui.settings.compat.SettingsViewModel
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber
import java.time.Instant
import java.util.UUID
import android.graphics.Color as AndroidColor

class ItemDetailsFragment : Fragment() {

	private val viewModel: ItemDetailsViewModel by viewModel()
	private val navigationRepository: NavigationRepository by inject()
	private val playbackHelper: PlaybackHelper by inject()
	private val mediaManager: MediaManager by inject()
	private val userPreferences: UserPreferences by inject()
	private val userSettingPreferences: UserSettingPreferences by inject()
	private val trackSelector: PrePlaybackTrackSelector by inject()
	private val playbackLauncher: PlaybackLauncher by inject()
	private val dataRefreshService: DataRefreshService by inject()
	private val tentacleRepository: org.jellyfin.androidtv.data.repository.TentacleRepository by inject()
	private val themeMusicPlayer: ThemeMusicPlayer by inject()
	private val settingsViewModel by activityViewModel<SettingsViewModel>()

	private var backdropImage: ImageView? = null
	// The backdrop shown (url + blur) and its load: uiState emits many times per item (seasons,
	// cast, refreshes), and each emission used to fetch, blur and set the same picture again.
	private var backdropKey: String? = null
	private var backdropJob: Job? = null
	private var gradientView: View? = null
	private var sidebarId: Int = View.NO_ID
	private var contentId: Int = View.NO_ID
	private var toolbarId: Int = View.NO_ID
	private var lastFocusedBeforeSidebar: View? = null
	private var toolbarOverlayView: View? = null
	private var navbarOverlayView: View? = null
	private var mainContainer: FrameLayout? = null
	private val scrollToTop = mutableStateOf(false)
	private var lastUpdated: Instant = Instant.now()

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View {
		sidebarId = View.generateViewId()
		contentId = View.generateViewId()
		toolbarId = View.generateViewId()

		val mainContainer = object : FrameLayout(requireContext()) {
			override fun dispatchKeyEvent(event: KeyEvent): Boolean {
				if (event.action == KeyEvent.ACTION_DOWN) {
					// Intercept RIGHT when focus is in sidebar to redirect to content
					if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
						val sidebar = findViewById<View>(sidebarId)
						val focused = findFocus()
						if (sidebar != null && focused != null && isDescendantOf(focused, sidebar)) {
							// Restore focus to where the user was before entering the sidebar
							val restoreTarget = lastFocusedBeforeSidebar
							if (restoreTarget != null && restoreTarget.isAttachedToWindow && restoreTarget.isFocusable) {
								restoreTarget.requestFocus()
								scrollToTop.value = true
								return true
							}
							// Fallback to content ComposeView
							val content = findViewById<View>(contentId)
							if (content != null) {
								content.requestFocus()
								scrollToTop.value = true
								return true
							}
						}
					}

					// Intercept DOWN when focus is in top toolbar to redirect to content
					if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
						val toolbar = findViewById<View>(toolbarId)
						val focused = findFocus()
						if (toolbar != null && focused != null && isDescendantOf(focused, toolbar)) {
							val restoreTarget = lastFocusedBeforeSidebar
							if (restoreTarget != null && restoreTarget.isAttachedToWindow && restoreTarget.isFocusable) {
								restoreTarget.requestFocus()
								scrollToTop.value = true
								return true
							}
							val content = findViewById<View>(contentId)
							if (content != null) {
								content.requestFocus()
								scrollToTop.value = true
								return true
							}
						}
					}
				}

				// Consume LEFT when already in sidebar so focus doesn't get trapped
				if (event.action == KeyEvent.ACTION_DOWN &&
					event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
					val sidebar = findViewById<View>(sidebarId)
					val focused = findFocus()
					if (sidebar != null && focused != null && isDescendantOf(focused, sidebar)) {
						return true
					}
				}

				// Consume UP when already in toolbar so focus doesn't get trapped
				if (event.action == KeyEvent.ACTION_DOWN &&
					event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
					val toolbar = findViewById<View>(toolbarId)
					val focused = findFocus()
					if (toolbar != null && focused != null && isDescendantOf(focused, toolbar)) {
						return true
					}
				}

				// Let children (Compose) process the event first
				val handled = super.dispatchKeyEvent(event)

				// If LEFT wasn't handled by Compose (focus is at left edge), redirect to sidebar
				// Only on fresh press (repeatCount == 0) to avoid triggering when holding left to fast-scroll
				if (!handled && event.action == KeyEvent.ACTION_DOWN &&
					event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.repeatCount == 0) {
					val sidebar = findViewById<View>(sidebarId)
					if (sidebar != null && sidebar.isVisible) {
						// Save current focus before entering sidebar
						lastFocusedBeforeSidebar = findFocus()
						sidebar.requestFocus()
						return true
					}
				}

				// If UP wasn't handled by Compose (focus is at top edge), redirect to toolbar
				// Only on fresh press (repeatCount == 0) to avoid triggering when holding up
				if (!handled && event.action == KeyEvent.ACTION_DOWN &&
					event.keyCode == KeyEvent.KEYCODE_DPAD_UP && event.repeatCount == 0) {
					val toolbar = findViewById<View>(toolbarId)
					if (toolbar != null && toolbar.isVisible) {
						lastFocusedBeforeSidebar = findFocus()
						toolbar.requestFocus()
						return true
					}
				}

				return handled
			}
		}.apply {
			layoutParams = ViewGroup.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT
			)
			setBackgroundColor(AndroidColor.parseColor("#0A0A0A"))
		}
		this.mainContainer = mainContainer

		backdropJob?.cancel()
		backdropKey = null
		backdropImage = ImageView(requireContext()).apply {
			layoutParams = FrameLayout.LayoutParams(
				FrameLayout.LayoutParams.MATCH_PARENT,
				FrameLayout.LayoutParams.MATCH_PARENT
			)
			scaleType = ImageView.ScaleType.CENTER_CROP
			alpha = 0.8f
		}
		mainContainer.addView(backdropImage)

		gradientView = View(requireContext()).apply {
			layoutParams = FrameLayout.LayoutParams(
				FrameLayout.LayoutParams.MATCH_PARENT,
				FrameLayout.LayoutParams.MATCH_PARENT
			)
			setBackgroundResource(R.drawable.detail_backdrop_gradient)
		}
		mainContainer.addView(gradientView)

		val contentView = ComposeView(requireContext()).apply {
			id = contentId
			layoutParams = FrameLayout.LayoutParams(
				FrameLayout.LayoutParams.MATCH_PARENT,
				FrameLayout.LayoutParams.MATCH_PARENT
			)
			setContent {
				JellyfinTheme {
					ItemDetailsContent()
				}
			}
		}
		mainContainer.addView(contentView)

		setupNavbar()

		return mainContainer
	}

	private fun setupNavbar() {
		val container = mainContainer ?: return

		navbarOverlayView?.let { container.removeView(it) }
		navbarOverlayView = null
		toolbarOverlayView = null

		val navbarPosition = userPreferences[UserPreferences.navbarPosition]

		when (navbarPosition) {
			NavbarPosition.LEFT -> {
				val sidebarOverlay = ComposeView(requireContext()).apply {
					id = sidebarId
					layoutParams = FrameLayout.LayoutParams(
						FrameLayout.LayoutParams.WRAP_CONTENT,
						FrameLayout.LayoutParams.MATCH_PARENT
					)
					setContent {
						LeftSidebarNavigation(
							activeButton = NavbarActiveButton.None,
						)
					}
				}
				navbarOverlayView = sidebarOverlay
				container.addView(sidebarOverlay)
			}
			NavbarPosition.TOP -> {
				val toolbarOverlay = ComposeView(requireContext()).apply {
					id = toolbarId
					layoutParams = FrameLayout.LayoutParams(
						FrameLayout.LayoutParams.MATCH_PARENT,
						FrameLayout.LayoutParams.WRAP_CONTENT
					)
					setContent {
						Navbar(
							activeButton = NavbarActiveButton.None,
						)
					}
				}
				toolbarOverlayView = toolbarOverlay
				navbarOverlayView = toolbarOverlay
				container.addView(toolbarOverlay)
			}
		}
	}

	private fun isDescendantOf(view: View, ancestor: View): Boolean {
		var current: android.view.ViewParent? = view.parent
		while (current != null) {
			if (current === ancestor) return true
			current = current.parent
		}
		return false
	}

	private fun setToolbarVisible(visible: Boolean) {
		val toolbar = toolbarOverlayView ?: return
		if (visible) {
			toolbar.animate().cancel()
			toolbar.visibility = View.VISIBLE
			toolbar.animate()
				.alpha(1f)
				.translationY(0f)
				.setDuration(200)
				.start()
		} else {
			toolbar.animate().cancel()
			toolbar.animate()
				.alpha(0f)
				.translationY(-toolbar.height.toFloat())
				.setDuration(200)
				.withEndAction { toolbar.visibility = View.GONE }
				.start()
		}
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)

		settingsViewModel.settingsClosedCounter
			.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
			.onEach { setupNavbar() }
			.launchIn(lifecycleScope)

		val itemIdStr = arguments?.getString("ItemId")
		val serverIdStr = arguments?.getString("ServerId")

		val itemId = Utils.uuidOrNull(itemIdStr) ?: return
		val serverId = Utils.uuidOrNull(serverIdStr)

		viewModel.loadItem(itemId, serverId)

		viewModel.uiState
			.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
			.onEach { uiState ->
				val item = uiState.item
				if (item != null) {
					// Play theme music for the item
					themeMusicPlayer.playThemeMusicForItem(item)

					if (item.type == BaseItemKind.PERSON || item.type == BaseItemKind.PLAYLIST) {
						backdropImage?.isVisible = false
						gradientView?.isVisible = false
					} else {
						backdropImage?.isVisible = true
						gradientView?.isVisible = true
						val blurAmount = userSettingPreferences[UserSettingPreferences.detailsBackgroundBlurAmount]
						val spec = detailsBackdropSpec(Build.VERSION.SDK_INT, blurAmount)
						val backdropUrl = getBackdropUrl(item, spec.maxWidth)
						val key = backdropUrl?.let { "$it|$blurAmount" }
						if (backdropUrl != null && key != backdropKey) {
						backdropKey = key
						val imageLoader = coil3.SingletonImageLoader.get(requireContext())
						backdropJob?.cancel()
						backdropJob = lifecycleScope.launch {
							val request = coil3.request.ImageRequest.Builder(requireContext())
								.data(backdropUrl)
								.apply {
									if (spec.cpuBlur) {
										// Small and in software memory: the CPU blur reads its pixels and
										// the heavy blur hides the resolution; the view scales it up.
										size(spec.decodeWidth, spec.decodeHeight)
										precision(coil3.size.Precision.INEXACT)
										allowHardware(false)
									}
								}
								.build()
							val result = imageLoader.execute(request)
							val bitmap = result.image?.toBitmap()
							if (bitmap != null) {
								val finalBitmap: android.graphics.Bitmap = if (spec.cpuBlur) {
									withContext(Dispatchers.Default) { BitmapBlur.blurAtSize(bitmap, blurAmount) }
								} else {
									if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurAmount > 0) {
										// On Android 12+, apply RenderEffect blur
										backdropImage?.setRenderEffect(
											android.graphics.RenderEffect.createBlurEffect(
												blurAmount.toFloat(), blurAmount.toFloat(),
												android.graphics.Shader.TileMode.CLAMP
											)
										)
									}
									bitmap
								}
								backdropImage?.setImageBitmap(finalBitmap)
								backdropImage?.alpha = 0.8f
							} else if (backdropKey == key) {
								// Failed: let the next emission try again
								backdropKey = null
							}
						}
					}
					}
				}
			}
			.launchIn(lifecycleScope)
	}

	override fun onResume() {
		super.onResume()

		viewLifecycleOwner.lifecycleScope.launch {
			delay(750)
			if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch

			val lastPlaybackTime = dataRefreshService.lastPlayback ?: return@launch
			val currentItem = viewModel.uiState.value.item ?: return@launch
			if (currentItem.type == BaseItemKind.MUSIC_ARTIST) return@launch

			val recentPlayback = lastPlaybackTime.isAfter(lastUpdated) ||
				Instant.now().toEpochMilli() - lastPlaybackTime.toEpochMilli() < 2000
			if (!recentPlayback) return@launch

			val lastPlayedItem = dataRefreshService.lastPlayedItem
			if (currentItem.type == BaseItemKind.EPISODE && lastPlayedItem != null &&
				currentItem.id != lastPlayedItem.id && lastPlayedItem.type == BaseItemKind.EPISODE
			) {
				viewModel.loadItem(lastPlayedItem.id)
				dataRefreshService.lastPlayedItem = null
			} else {
				viewModel.refreshItem(currentItem.id)
			}
			lastUpdated = Instant.now()
		}
	}

	override fun onDestroyView() {
		themeMusicPlayer.stop()
		toolbarOverlayView = null
		super.onDestroyView()
	}

	@Composable
	private fun ItemDetailsContent() {
		val uiState by viewModel.uiState.collectAsState()

		if (uiState.isLoading) {
			Box(
				modifier = Modifier.fillMaxSize(),
				contentAlignment = Alignment.Center,
			) {
				CircularProgressIndicator()
			}
		} else {
			val item = uiState.item
			if (item == null) {
				ItemLoadFailedContent(uiState.loadFailure ?: ItemLoadFailure.UNREACHABLE)
				return
			}

			when (item.type) {
				BaseItemKind.PERSON -> PersonDetailsContent(uiState, showBackdrop = true)
				BaseItemKind.SEASON -> SeasonDetailsContent(uiState, showBackdrop = false)
				BaseItemKind.PLAYLIST -> MainDetailsContent(uiState, showBackdrop = true)
				else -> MainDetailsContent(uiState, showBackdrop = false)
			}
		}
	}

	/**
	 * The item could not be loaded. This used to be a blank page with nothing to focus, which
	 * stayed blank after the server came back: Back was the only way out (#18).
	 */
	@Composable
	private fun ItemLoadFailedContent(failure: ItemLoadFailure) {
		val retryFocus = remember { FocusRequester() }
		LaunchedEffect(failure) { runCatching { retryFocus.requestFocus() } }

		Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
			Column(horizontalAlignment = Alignment.CenterHorizontally) {
				Text(
					when (failure) {
						ItemLoadFailure.UNREACHABLE -> "Couldn't reach the server"
						ItemLoadFailure.NOT_FOUND -> "This item isn't available any more"
					},
					fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White,
				)
				Spacer(modifier = Modifier.height(8.dp))
				Text(
					when (failure) {
						ItemLoadFailure.UNREACHABLE -> "It didn't answer in time. Check that it's running, then try again."
						ItemLoadFailure.NOT_FOUND -> "It may have been removed from the library."
					},
					fontSize = 15.sp, color = Color.White.copy(alpha = 0.65f),
				)
				Spacer(modifier = Modifier.height(24.dp))
				Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
					org.jellyfin.androidtv.ui.base.button.Button(
						onClick = { viewModel.retry() },
						modifier = Modifier.focusRequester(retryFocus),
					) { Text("Try again") }
					org.jellyfin.androidtv.ui.base.button.Button(
						onClick = {
							if (navigationRepository.canGoBack) navigationRepository.goBack()
							else navigationRepository.navigate(Destinations.home)
						},
					) { Text("Back") }
				}
			}
		}
	}

	@Composable
	private fun MainDetailsContent(uiState: ItemDetailsUiState, showBackdrop: Boolean = true) {
		val item = uiState.item ?: return
		val listState = rememberLazyListState()
		val playButtonFocusRequester = remember { FocusRequester() }
		val collectionFirstItemFocusRequester = remember { FocusRequester() }
		val scrollLockScope = rememberCoroutineScope()

		val shouldScrollToTop by scrollToTop
		LaunchedEffect(shouldScrollToTop) {
			if (shouldScrollToTop) {
				listState.scrollToItem(0)
				scrollToTop.value = false
			}
		}

		val isEpisode = item.type == BaseItemKind.EPISODE
		val isSeries = item.type == BaseItemKind.SERIES
		val isBoxSet = item.type == BaseItemKind.BOX_SET
		val isMusicAlbum = item.type == BaseItemKind.MUSIC_ALBUM
		val isMusicArtist = item.type == BaseItemKind.MUSIC_ARTIST
		val isPlaylist = item.type == BaseItemKind.PLAYLIST

		// Tentacle-controlled delete permission (only for downloaded content, not VOD)
		var tentacleCanDelete by remember { mutableStateOf(false) }
		var tentacleCanReportWrong by remember { mutableStateOf(false) }
		var tentacleTmdbId by remember { mutableStateOf<Int?>(null) }
		var tentacleInSonarr by remember { mutableStateOf(false) }
		// "Bad copy? Get another one": (media type, tmdb id) when this viewer may replace it.
		var tentacleReplaceTarget by remember { mutableStateOf<Pair<String, Int>?>(null) }
		// "Get a better copy" (server #906): the film's Discover detail when it is offered.
		var tentacleBetterCopy by remember { mutableStateOf<DiscoverDetail?>(null) }
		if (item.type == BaseItemKind.EPISODE && item.seriesId != null
			&& !(item.path ?: item.mediaSources?.firstOrNull()?.path ?: "").endsWith(".strm", ignoreCase = true)) {
			LaunchedEffect(item.id) {
				val seriesTmdb = try {
					viewModel.effectiveApi.userLibraryApi.getItem(item.seriesId!!).content.providerIds?.get("Tmdb")?.toIntOrNull()
				} catch (e: Exception) {
					null
				}
				if (seriesTmdb != null && tentacleRepository.getDiscoverDetail("series", seriesTmdb)?.canReplace == true) {
					tentacleReplaceTarget = "series" to seriesTmdb
				}
			}
		}
		if (item.type == BaseItemKind.MOVIE || item.type == BaseItemKind.SERIES) {
			LaunchedEffect(item.id) {
				val tmdbId = item.providerIds?.get("Tmdb")?.toIntOrNull()
				if (tmdbId != null) {
					val mediaType = if (item.type == BaseItemKind.MOVIE) "movie" else "series"
					val detail = tentacleRepository.getDiscoverDetail(mediaType, tmdbId)
					tentacleCanDelete = detail?.canDelete == true
					tentacleCanReportWrong = detail?.canReportWrong == true
					if (item.type == BaseItemKind.MOVIE && detail?.canReplace == true) tentacleReplaceTarget = "movie" to tmdbId
					if (item.type == BaseItemKind.MOVIE && detail?.canBetterCopy == true) tentacleBetterCopy = detail
					if (item.type == BaseItemKind.SERIES) {
						tentacleTmdbId = tmdbId
						val sonarrInfo = tentacleRepository.getSonarrEpisodes(tmdbId)
						tentacleInSonarr = sonarrInfo?.inSonarr == true
					}
				}
			}
		}

		val backdropUrl = getBackdropUrl(item)
		val posterUrl = getPosterUrl(item)
		val logoUrl = getLogoUrl(item)

		// Playlist rotating backdrop state
		var focusedBackdropUrl by remember { mutableStateOf<String?>(null) }
		val playlistBackdropUrls = if (isPlaylist) {
			remember(uiState.tracks) {
				uiState.tracks.mapNotNull { getBackdropUrl(it) }.distinct().take(10)
			}
		} else {
			emptyList()
		}
		var playlistBackdropIndex by remember { mutableStateOf(0) }

		if (isPlaylist) {
			LaunchedEffect(playlistBackdropUrls) {
				if (playlistBackdropUrls.size > 1) {
					while (true) {
						delay(8000)
						if (focusedBackdropUrl == null) {
							playlistBackdropIndex = (playlistBackdropIndex + 1) % playlistBackdropUrls.size
						}
					}
				}
			}
		}

		Box(modifier = Modifier.fillMaxSize()) {
			if (showBackdrop && isPlaylist) {
				val displayUrl = focusedBackdropUrl ?: playlistBackdropUrls.getOrNull(playlistBackdropIndex)
				if (displayUrl != null) {
					Crossfade(
						targetState = displayUrl,
						animationSpec = tween(1000),
						label = "playlist_backdrop_slideshow",
					) { url ->
						AsyncImage(
							model = url,
							contentDescription = null,
							modifier = Modifier
								.fillMaxSize()
								.graphicsLayer { alpha = 0.6f },
							contentScale = ContentScale.Crop,
						)
						Box(
							modifier = Modifier
								.fillMaxSize()
								.background(
									brush = androidx.compose.ui.graphics.Brush.verticalGradient(
										colors = listOf(
											Color.Black.copy(alpha = 0.3f),
											Color.Black.copy(alpha = 0.6f),
										),
									),
								),
						)
					}
				} else {
					Box(
						modifier = Modifier
							.fillMaxSize()
							.background(
								brush = androidx.compose.ui.graphics.Brush.linearGradient(
									colors = listOf(
										Color(0xFF1A1A2E),
										Color(0xFF16213E),
										Color(0xFF0F3460),
									),
								),
							),
					)
				}
			} else if (showBackdrop) {
				DetailBackdrop(imageUrl = backdropUrl, blurAmount = userSettingPreferences[UserSettingPreferences.detailsBackgroundBlurAmount])
			}

			// Track action dialog state
			var trackActionIndex by remember { mutableStateOf<Int?>(null) }

			val trackActionIndex2 = trackActionIndex
			if (trackActionIndex2 != null && trackActionIndex2 in uiState.tracks.indices) {
				val actionTrack = uiState.tracks[trackActionIndex2]
				val isPlaylist = item.type == BaseItemKind.PLAYLIST
				val canRemoveFromPlaylist = isPlaylist && item.canDelete == true
				val actions = buildList {
					// Open for non-audio items in playlists (e.g. video items)
					if (actionTrack.type != BaseItemKind.AUDIO) {
						add(TrackAction(
							label = getString(R.string.lbl_open),
							onClick = {
								navigationRepository.navigate(
									Destinations.itemDetails(actionTrack.id, viewModel.serverId)
								)
							},
						))
					}

					// Play from here plays all tracks starting from the selected index
					add(TrackAction(
						label = getString(R.string.lbl_play_from_here),
						onClick = {
							val trackIds = uiState.tracks.subList(trackActionIndex2, uiState.tracks.size).map { it.id }
							playbackHelper.retrieveAndPlay(trackIds, false, null, null, requireContext())
						},
					))

					// Play only the selected track
					add(TrackAction(
						label = getString(R.string.lbl_play),
						onClick = {
							playbackHelper.retrieveAndPlay(actionTrack.id, false, requireContext())
						},
					))

					// Add to queue - audio items only
					if (actionTrack.type == BaseItemKind.AUDIO) {
						add(TrackAction(
							label = getString(R.string.lbl_add_to_queue),
							onClick = {
								mediaManager.queueAudioItem(actionTrack)
							},
						))
					}

					// Instant mix - audio items only
					if (actionTrack.type == BaseItemKind.AUDIO) {
						add(TrackAction(
							label = getString(R.string.lbl_instant_mix),
							onClick = {
								playbackHelper.playInstantMix(requireContext(), actionTrack)
							},
						))
					}

					// Remove from playlist
					if (canRemoveFromPlaylist && actionTrack.playlistItemId != null) {
						add(TrackAction(
							label = getString(R.string.lbl_remove_from_playlist),
							onClick = {
								viewModel.removeFromPlaylist(trackActionIndex2)
							},
						))
					}
				}

				TrackActionDialog(
					trackTitle = actionTrack.name ?: "",
					actions = actions,
					onDismiss = { trackActionIndex = null },
				)
			}

			LazyColumn(
				state = listState,
				contentPadding = PaddingValues(top = 100.dp, start = 48.dp, end = 48.dp, bottom = 48.dp),
				modifier = Modifier.fillMaxSize(),
			) {
				item {
					Row(
						modifier = Modifier.fillMaxWidth()
							.then(if (isBoxSet) Modifier.focusable() else Modifier),
						horizontalArrangement = Arrangement.SpaceBetween,
					) {
							Column(
								modifier = Modifier.weight(1f).padding(end = if (posterUrl != null) 24.dp else 0.dp),
						) {
							if (isEpisode) {
								Row(verticalAlignment = Alignment.CenterVertically) {
									item.seriesName?.let { seriesName ->
										Text(
											text = seriesName,
											fontSize = 16.sp,
											fontWeight = FontWeight.W500,
											color = Color.White.copy(alpha = 0.7f),
										)
									}
									if (item.parentIndexNumber != null && item.indexNumber != null) {
										Spacer(modifier = Modifier.width(8.dp))
										Text(
											text = "S${item.parentIndexNumber} E${item.indexNumber}",
											fontSize = 13.sp,
											color = Color.White.copy(alpha = 0.5f),
											modifier = Modifier
												.background(
													Color.White.copy(alpha = 0.1f),
													JellyfinTheme.shapes.extraSmall,
												)
												.padding(horizontal = 8.dp, vertical = 2.dp),
										)
									}
								}
								Spacer(modifier = Modifier.height(8.dp))
							}

							if (logoUrl != null) {
								AsyncImage(
									model = logoUrl,
									contentDescription = item.name,
									modifier = Modifier
										.width(300.dp)
										.height(80.dp),
									contentScale = ContentScale.Fit,
									alignment = Alignment.CenterStart,
								)
								if (isEpisode && !item.name.isNullOrEmpty()) {
									Spacer(modifier = Modifier.height(6.dp))
									Text(
										text = item.name ?: "",
										fontSize = 22.sp,
										fontWeight = FontWeight.W600,
										color = Color.White.copy(alpha = 0.9f),
										maxLines = 2,
										overflow = TextOverflow.Ellipsis,
										lineHeight = 28.sp,
									)
								}
							} else {
								Text(
									text = item.name ?: "",
									fontSize = 32.sp,
									fontWeight = FontWeight.W700,
									color = Color.White,
									maxLines = 2,
									overflow = TextOverflow.Ellipsis,
									lineHeight = 38.sp,
								)
							}

							Spacer(modifier = Modifier.height(10.dp))
							InfoRow(item, isSeries, uiState)
							Spacer(modifier = Modifier.height(6.dp))
							InfoRowMultipleRatings(item = item)
							Spacer(modifier = Modifier.height(10.dp))

							item.taglines?.firstOrNull()?.let { tagline ->
								Text(
									text = "\u201C$tagline\u201D",
									fontSize = 16.sp,
									fontStyle = FontStyle.Italic,
									color = Color.White.copy(alpha = 0.6f),
									lineHeight = 22.sp,
								)
								Spacer(modifier = Modifier.height(8.dp))
							}

							item.overview?.let { overview ->
								Text(
									text = overview,
									fontSize = 15.sp,
									color = Color.White.copy(alpha = 0.8f),
									lineHeight = 24.sp,
									maxLines = 4,
									overflow = TextOverflow.Ellipsis,
								)
							}
						}

						if (posterUrl != null) {
							PosterImage(
								imageUrl = posterUrl,
								// Judged by the artwork rather than the kind of
								// item, so 16:9 content — a YouTube video, a
								// home video — is framed correctly without this
								// screen knowing where it came from. A 16:9
								// image in a 2:3 frame is letterboxed into a
								// strip with dead space above and below.
								isLandscape = isEpisode || item.hasLandscapeArtwork(),
								isSquare = isMusicAlbum || isMusicArtist || isPlaylist,
								item = item,
							)
						}
					}

					if (!isBoxSet) {
						Spacer(modifier = Modifier.height(24.dp))
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.focusRestorer(playButtonFocusRequester)
								.onFocusChanged { focusState ->
									if (focusState.hasFocus) {
										scrollLockScope.launch(Dispatchers.Main.immediate) {
											listState.scrollToItem(0)
											listState.scroll(MutatePriority.UserInput) {
												delay(100)
											}
										}
									}
								}
								.onPreviewKeyEvent { event ->
									if (event.type == KeyEventType.KeyDown &&
										(event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
									) {
										scrollLockScope.launch(Dispatchers.Main.immediate) {
											listState.scroll(MutatePriority.UserInput) {
												delay(50)
											}
										}
									}
									false
								},
							horizontalArrangement = Arrangement.Center,
						) {
							ActionButtonsRow(item, uiState, playButtonFocusRequester, tentacleCanDelete, tentacleTmdbId, tentacleInSonarr, tentacleCanReportWrong, tentacleReplaceTarget, tentacleBetterCopy) { tentacleBetterCopy = null }
						}
					}
				}

				item {
					Column(
						modifier = Modifier
							.then(if (isBoxSet) Modifier.focusable() else Modifier),
					) {
						Spacer(modifier = Modifier.height(24.dp))
						if (isPlaylist) {
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.clip(RoundedCornerShape(8.dp))
								.background(Color.White.copy(alpha = 0.03f))
								.border(
									1.dp,
									Color.White.copy(alpha = 0.06f),
									RoundedCornerShape(8.dp),
								)
								.padding(vertical = 12.dp, horizontal = 18.dp),
							verticalAlignment = Alignment.CenterVertically,
						) {
							Text(
								text = stringResource(R.string.select_reorder_items),
								fontSize = 14.sp,
								color = Color.White.copy(alpha = 0.6f),
							)
						}
					} else {
						MetadataSection(item, uiState)
					}
					}
				}

				// ---- Next Up ----
				if (uiState.nextUp.isNotEmpty()) {
					item {
						SectionWithCards(
							title = stringResource(R.string.lbl_next_up),
							items = uiState.nextUp,
							isLandscape = true,
						)
					}
				}

				// ---- Seasons ----
				if (isSeries && uiState.seasons.isNotEmpty()) {
					item {
						SeasonsSection(uiState.seasons)
					}
				}

				// ---- Episodes ----
				if (isEpisode && uiState.episodes.isNotEmpty()) {
					item {
						EpisodesHorizontalSection(
							title = item.parentIndexNumber?.let { stringResource(R.string.lbl_season_episodes,it) } ?: stringResource(R.string.lbl_episodes),
							episodes = uiState.episodes,
							currentEpisodeId = item.id,
						)
					}
				}

				// ---- Collection items ----
				if (isBoxSet && uiState.collectionItems.isNotEmpty()) {
					item {
						CollectionItemsGrid(
							items = uiState.collectionItems,
							firstItemFocusRequester = collectionFirstItemFocusRequester,
						)
					}
				}

				// ---- Albums (Music Artist) ----
				if (uiState.albums.isNotEmpty()) {
					item {
						SectionWithCards(
							title = stringResource(R.string.lbl_albums),
							items = uiState.albums,
							isSquare = true,
						)
					}
				}

				// ---- Tracks (Music Album / Playlist) ----
				if (uiState.tracks.isNotEmpty()) {
					val canReorder = isPlaylist && item.canDelete == true

					item {
						Text(
							text = stringResource(R.string.lbl_tracks),
							fontSize = 22.sp,
							fontWeight = FontWeight.W600,
							color = Color.White,
							modifier = Modifier.padding(top = 16.dp, bottom = 16.dp),
						)
					}

					items(uiState.tracks.size, key = { uiState.tracks[it].id }) { index ->
						val track = uiState.tracks[index]
						TrackItemCard(
							trackNumber = track.indexNumber ?: (index + 1),
							title = track.name ?: "",
							artist = track.artists?.firstOrNull() ?: track.albumArtist,
							runtime = track.runTimeTicks?.let { TimeUtils.formatMillis(it / 10_000) },
							// OK plays, a long press of OK (or Menu) opens its menu, as everywhere else in
							// the app; it was the other way round (holding OK played, seen on the Sony)
							onClick = {
								playbackHelper.retrieveAndPlay(track.id, false, requireContext())
							},
							onMenuAction = {
								trackActionIndex = index
							},
							onFocused = if (isPlaylist) {
								{ focusedBackdropUrl = getBackdropUrl(track) }
							} else {
								null
							},
							onMoveUp = if (canReorder && index > 0) {
								{ viewModel.movePlaylistItem(index, index - 1) }
							} else null,
							onMoveDown = if (canReorder && index < uiState.tracks.size - 1) {
								{ viewModel.movePlaylistItem(index, index + 1) }
							} else null,
							isFirst = index == 0,
							isLast = index == uiState.tracks.size - 1,
							modifier = Modifier.padding(bottom = 12.dp),
						)
					}
				}

				// ---- Cast & Crew ----
				if (uiState.cast.isNotEmpty()) {
					item {
						CastSection(uiState.cast)
					}
				}

				// ---- Additional Parts ----
				if (uiState.additionalParts.isNotEmpty()) {
					item {
						SectionWithCards(
							title = stringResource(R.string.lbl_additional_parts),
							items = uiState.additionalParts,
						)
					}
				}

				// ---- Specials ----
				if (uiState.specials.isNotEmpty()) {
					item {
						SectionWithCards(
							title = stringResource(R.string.lbl_specials),
							items = uiState.specials,
						)
					}
				}

				// ---- More Like This ----
				if (uiState.similar.isNotEmpty()) {
					item {
						SectionWithCards(
							title = stringResource(R.string.lbl_more_like_this),
							items = uiState.similar,
							isSquare = isMusicArtist || isMusicAlbum,
							onItemFocused = if (isPlaylist) {
								{ focusItem -> focusedBackdropUrl = getBackdropUrl(focusItem) }
							} else {
								null
							},
						)
					}
				}
			}
		}

		LaunchedEffect(listState) {
			snapshotFlow {
				listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
			}.collect { (index, offset) ->
				setToolbarVisible(index == 0 && offset < 200)
			}
		}

		LaunchedEffect(item.id) {
			for (attempt in 1..5) {
				delay(if (attempt == 1) 300L else 200L)
				try {
					if (!isBoxSet) {
						playButtonFocusRequester.requestFocus()
					} else {
						collectionFirstItemFocusRequester.requestFocus()
					}
					delay(16)
					listState.scroll(MutatePriority.UserInput) { scrollBy(0f) }
					listState.scrollToItem(0)
					break
				} catch (_: Exception) {
					// Composable not yet laid out, retry
				}
			}
		}
	}

	@Composable
	private fun InfoRow(
		item: BaseItemDto,
		isSeries: Boolean,
		uiState: ItemDetailsUiState,
	) {
		val badges = uiState.badges
		val selectedSource = item.mediaSources?.getOrNull(uiState.selectedMediaSourceIndex)
		Row(
			verticalAlignment = Alignment.CenterVertically,
			modifier = Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.spacedBy(2.dp),
		) {
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(0.dp),
			) {
				val metadataItems = buildList<@Composable () -> Unit> {
					// Year; for a Tentacle YouTube video "YouTube · <channel>" (or nothing)
					if (item.hasTentacleLabel) item.tentacleLabel?.let { add { InfoItemText(text = it) } }
					else item.productionYear?.let { add { InfoItemText(text = it.toString()) } }

					// Runtime + Ends At (movies only)
					if (!isSeries) {
						val runtimeTicks = selectedSource?.runTimeTicks ?: item.runTimeTicks
						runtimeTicks?.let {
							add { RuntimeInfo(it) }
							add { InfoItemText(
									text = stringResource(
										R.string.lbl_playback_control_ends,
										getEndsAt(it)
									)
								)
							}
						}
					}

					// Series-specific: Season count + status badge
					if (isSeries) {
						// Season count
						val seasonCount = item.childCount ?: 0
						if (seasonCount > 0) {
							add {
								InfoItemText(
									text = pluralStringResource(
										R.plurals.season_count,
										seasonCount,
										seasonCount
									)
								)
							}
						}

						// Status badge
						item.status?.lowercase()?.let { status ->
							if (status == "continuing" || status == "ended") {
								val labelRes = if (status == "continuing")
									R.string.lbl__continuing
								else
									R.string.lbl_ended

								val bgColor = if (status == "continuing")
									InfoRowColors.Green.first
								else
									InfoRowColors.Red.first

								add {
									InfoItemBadge(
										text = stringResource(labelRes),
										bgColor = bgColor,
										color = Color.White
									)
								}
							}
						}
					}

					// Rating
					item.officialRating?.let { rating ->
						add { InfoItemBadge(text = rating) }
					}
				}
				metadataItems.forEachIndexed { index, content ->
					content()
					if (index < metadataItems.size - 1) {
						InfoItemSeparator()
					}
				}
				if (badges.isNotEmpty()) {
					if (metadataItems.isNotEmpty()) InfoItemSeparator()
					Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
						badges.forEach { badge ->
							MediaBadgeChip(badge = badge)
						}
					}
				}
			}


		}
	}

	@Composable
	private fun ActionButtonsRow(
		item: BaseItemDto,
		uiState: ItemDetailsUiState,
		playButtonFocusRequester: FocusRequester,
		tentacleCanDelete: Boolean = false,
		tentacleTmdbId: Int? = null,
		tentacleInSonarr: Boolean = false,
		tentacleCanReportWrong: Boolean = false,
		tentacleReplaceTarget: Pair<String, Int>? = null,
		tentacleBetterCopy: DiscoverDetail? = null,
		onBetterCopyDone: () -> Unit = {},
	) {
		val hasPlaybackPosition = item.canResume
		val mediaSources = item.mediaSources
		val selectedSource = mediaSources?.getOrNull(uiState.selectedMediaSourceIndex) ?: mediaSources?.firstOrNull()
		val audioStreams = selectedSource?.mediaStreams?.filter { it.type == MediaStreamType.AUDIO } ?: emptyList()
		val subtitleStreams = selectedSource?.mediaStreams?.filter { it.type == MediaStreamType.SUBTITLE } ?: emptyList()
		val hasMultipleVersions = (mediaSources?.size ?: 0) > 1
		val canPlay = item.type in listOf(
			BaseItemKind.MOVIE, BaseItemKind.EPISODE, BaseItemKind.VIDEO,
			BaseItemKind.RECORDING, BaseItemKind.TRAILER, BaseItemKind.MUSIC_VIDEO,
			BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.PROGRAM,
			BaseItemKind.MUSIC_ALBUM, BaseItemKind.PLAYLIST, BaseItemKind.MUSIC_ARTIST,
		)

		// Dialog state
		var showAudioDialog by remember { mutableStateOf(false) }
		var showSubtitleDialog by remember { mutableStateOf(false) }
		var showVersionDialog by remember { mutableStateOf(false) }
		var showEpisodePicker by remember { mutableStateOf(false) }
		var showFixMatch by remember { mutableStateOf(false) }

		// The position can come in a moment after the page is back from the player: Resume appears, and
		// the button that had the focus (Play) now says Restart. The focus goes to Resume, unless it left.
		var onPlay by remember { mutableStateOf(false) }
		LaunchedEffect(hasPlaybackPosition) {
			if (hasPlaybackPosition && onPlay) runCatching { playButtonFocusRequester.requestFocus() }
		}

		Row(
			modifier = Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.Center,
		) {
			Row(
				horizontalArrangement = Arrangement.spacedBy(16.dp),
			) {
				if (hasPlaybackPosition && canPlay) {
					DetailActionButton(
						label = stringResource(R.string.lbl_resume_from,
							item.userData?.playbackPositionTicks?.let { formatDuration(it) } ?: ""),
						icon = ImageVector.vectorResource(R.drawable.ic_play),
						onClick = { handleResume(item) },
						modifier = Modifier.focusRequester(playButtonFocusRequester),
					)
				}

				if (canPlay) {
					DetailActionButton(
						label = if (hasPlaybackPosition) {
							stringResource(R.string.lbl_restart)
						} else stringResource(R.string.lbl_play),
						icon = if (hasPlaybackPosition)
							ImageVector.vectorResource(R.drawable.ic_loop)
						else
							ImageVector.vectorResource(R.drawable.ic_play),
						onClick = { handlePlay(item, uiState) },
						modifier = (if (!hasPlaybackPosition) Modifier.focusRequester(playButtonFocusRequester) else Modifier)
							.onFocusChanged { onPlay = it.hasFocus },
					)
				}

				if ((item.isFolder == true || item.type == BaseItemKind.MUSIC_ARTIST) && item.type != BaseItemKind.BOX_SET) {
					DetailActionButton(
						label = stringResource(R.string.lbl_shuffle),
						icon = ImageVector.vectorResource(R.drawable.ic_shuffle),
						onClick = { handleShuffle(item) },
					)
				}

				if (item.type == BaseItemKind.MUSIC_ARTIST) {
					DetailActionButton(
						label = stringResource(R.string.lbl_instant_mix),
						icon = ImageVector.vectorResource(R.drawable.ic_mix),
						onClick = { playbackHelper.playInstantMix(requireContext(), item) },
					)
				}

				if (hasMultipleVersions) {
					DetailActionButton(
						label = stringResource(R.string.select_version),
						icon = ImageVector.vectorResource(R.drawable.ic_guide),
						onClick = { showVersionDialog = true },
					)
				}

				if (audioStreams.size > 1) {
					DetailActionButton(
						label = stringResource(R.string.pref_audio),
						icon = ImageVector.vectorResource(R.drawable.ic_select_audio),
						onClick = { showAudioDialog = true },
					)
				}

				if (subtitleStreams.isNotEmpty()) {
					DetailActionButton(
						label = stringResource(R.string.pref_subtitles),
						icon = ImageVector.vectorResource(R.drawable.ic_select_subtitle),
						onClick = { showSubtitleDialog = true },
					)
				}

				if (hasPlayableTrailers(requireContext(), item)) {
					DetailActionButton(
						label = stringResource(R.string.lbl_trailer),
						icon = ImageVector.vectorResource(R.drawable.ic_trailer),
						onClick = { playTrailers(item) },
					)
				}

				if (item.userData != null && item.type != BaseItemKind.PERSON && item.type != BaseItemKind.MUSIC_ARTIST) {
						DetailActionButton(
						label = if (item.userData?.played == true) {
							stringResource(R.string.lbl_watched)
						} else stringResource(R.string.lbl_unwatched),
						icon = ImageVector.vectorResource(R.drawable.ic_check),
						onClick = { viewModel.toggleWatched() },
						isActive = item.userData?.played == true,
						activeColor = Color(0xFF2196F3),
					)
				}

				if (item.userData != null) {
					DetailActionButton(
						label = stringResource(R.string.lbl_favorite),
						icon = ImageVector.vectorResource(R.drawable.ic_heart),
						onClick = { viewModel.toggleFavorite() },
						isActive = item.userData?.isFavorite == true,
						activeColor = Color(0xFFFF4757),
					)
				}

				if (item.userData != null && item.type != BaseItemKind.PERSON) {
					DetailActionButton(
						label = stringResource(R.string.lbl_playlist),
						icon = ImageVector.vectorResource(R.drawable.ic_add),
						onClick = { showAddToPlaylistDialog(requireContext(), item.id) },
					)
				}

				if (item.type == BaseItemKind.EPISODE && item.seriesId != null) {
					DetailActionButton(
						label = stringResource(R.string.lbl_goto_series),
						icon = ImageVector.vectorResource(R.drawable.ic_tv),
						onClick = {
							item.seriesId?.let { seriesId ->
								navigationRepository.navigate(Destinations.itemDetails(seriesId, viewModel.serverId))
							}
						},
					)
				}

				if (item.type == BaseItemKind.SERIES && tentacleTmdbId != null) {
					DetailActionButton(
						label = if (tentacleInSonarr) "Manage Episodes" else "Add Episodes",
						icon = ImageVector.vectorResource(R.drawable.ic_add),
						onClick = { showEpisodePicker = true },
					)
				}

				if (tentacleCanDelete) {
					DetailActionButton(
						label = stringResource(R.string.lbl_delete),
						icon = ImageVector.vectorResource(R.drawable.ic_delete),
						onClick = { confirmDeleteItem(item) },
					)
				}

				// A downloaded movie or episode that is a dud (wrong language, burned-in
				// subtitles, broken audio, fake): blocklist its release, get another.
				tentacleReplaceTarget?.let { target ->
					DetailActionButton(
						label = "Bad copy?",
						icon = ImageVector.vectorResource(R.drawable.ic_refresh),
						onClick = { confirmReplaceCopy(item, target) },
					)
				}

				// A film that plays from the provider's stream: get a download at a
				// picked quality, which then takes the stream's place and is kept.
				tentacleBetterCopy?.let { detail ->
					DetailActionButton(
						label = "Better copy",
						icon = ImageVector.vectorResource(R.drawable.ic_get_app),
						onClick = { showBetterCopy(item, detail, onBetterCopyDone) },
					)
				}

				// Admin, IPTV movie: the provider's stream plays a different film.
				if (tentacleCanReportWrong) {
					DetailActionButton(
						label = "Wrong movie? Fix it",
						icon = ImageVector.vectorResource(R.drawable.ic_error),
						onClick = { showFixMatch = true },
					)
				}
			}
		}

		if (showFixMatch) {
			FixMatchDialog(item = item, onDismiss = { showFixMatch = false })
		}

		// Episode picker dialog
		if (showEpisodePicker && tentacleTmdbId != null) {
			Dialog(onDismissRequest = { showEpisodePicker = false }) {
				Box(
					modifier = Modifier
						.fillMaxWidth()
						.fillMaxHeight(0.9f)
						.clip(RoundedCornerShape(16.dp))
						.background(Color(0xFF1a1a2e))
				) {
					EpisodePickerContent(
						tmdbId = tentacleTmdbId,
						title = item.name ?: "",
						mode = if (tentacleInSonarr) EpisodePickerMode.MANAGE else EpisodePickerMode.DOWNLOAD_MORE,
						qualityProfileId = null,
						tentacleRepository = tentacleRepository,
						onDismiss = { showEpisodePicker = false },
						onComplete = { showEpisodePicker = false },
					)
				}
			}
		}

		// Audio track selector dialog
		if (showAudioDialog) {
			val audioTracks = trackSelector.getAudioTracks(item)
			if (audioTracks.isEmpty()) {
				val missingTrackText = stringResource(R.string.lbl_audio_track_missing)
				LaunchedEffect(Unit) {
					Toast.makeText(requireContext(), missingTrackText, Toast.LENGTH_SHORT).show()
					showAudioDialog = false
				}
			} else {
				val selectedAudioIndex = trackSelector.getSelectedAudioTrack(item.id.toString())
				val trackNames = audioTracks.map { trackSelector.getAudioTrackDisplayName(it) } + listOf("Default")
				val checkedIndex = audioTracks.indexOfFirst { it.index == selectedAudioIndex }
					.let { if (it == -1) trackNames.size - 1 else it }

				val prefAudioText = stringResource(R.string.pref_audio)
				val defaultText = stringResource(R.string.lbl_default)
				TrackSelectorDialog(
					title = stringResource(R.string.lbl_audio_track_title),
					options = trackNames,
					selectedIndex = checkedIndex,
					onSelect = { which ->
						if (which < audioTracks.size) {
							val track = audioTracks[which]
							trackSelector.setSelectedAudioTrack(item.id.toString(), track.index)
							Toast.makeText(requireContext(), "$prefAudioText: ${trackSelector.getAudioTrackDisplayName(track)}", Toast.LENGTH_SHORT).show()
						} else {
							trackSelector.setSelectedAudioTrack(item.id.toString(), null)
							Toast.makeText(requireContext(), "$prefAudioText: $defaultText", Toast.LENGTH_SHORT).show()
						}
						showAudioDialog = false
					},
					onDismiss = { showAudioDialog = false },
				)
			}
		}

		// Subtitle track selector dialog
		if (showSubtitleDialog) {
			val subtitleTracks = trackSelector.getSubtitleTracks(item)
			val selectedSubIndex = trackSelector.getSelectedSubtitleTrack(item.id.toString())
			val trackNames = listOf("None") + subtitleTracks.map { trackSelector.getSubtitleTrackDisplayName(it) } + listOf("Default")
			val checkedIndex = when {
				selectedSubIndex == -1 -> 0
				selectedSubIndex == null -> trackNames.size - 1
				else -> subtitleTracks.indexOfFirst { it.index == selectedSubIndex }.let { if (it == -1) trackNames.size - 1 else it + 1 }
			}

			val defaultText = stringResource(R.string.lbl_default)
			val subtitleText = stringResource(R.string.pref_subtitles)
			val noneText = stringResource(R.string.home_section_none)
			TrackSelectorDialog(
				title = stringResource(R.string.lbl_subtitle_track_title),
				options = trackNames,
				selectedIndex = checkedIndex,
				onSelect = { which ->
					when (which) {
						0 -> {
							trackSelector.setSelectedSubtitleTrack(item.id.toString(), -1)
							Toast.makeText(requireContext(), "$subtitleText: $noneText", Toast.LENGTH_SHORT).show()
						}
						trackNames.size - 1 -> {
							trackSelector.setSelectedSubtitleTrack(item.id.toString(), null)
							Toast.makeText(requireContext(), "$subtitleText: $defaultText", Toast.LENGTH_SHORT).show()
						}
						else -> {
							val track = subtitleTracks[which - 1]
							trackSelector.setSelectedSubtitleTrack(item.id.toString(), track.index)
							Toast.makeText(requireContext(), "$subtitleText: ${trackSelector.getSubtitleTrackDisplayName(track)}", Toast.LENGTH_SHORT).show()
						}
					}
					showSubtitleDialog = false
				},
				onDismiss = { showSubtitleDialog = false },
			)
		}

		// Version selector dialog
		if (showVersionDialog) {
			val versions = item.mediaSources ?: emptyList()
			val versionNames = versions.mapIndexed { i, source -> source.name ?: stringResource(R.string.lbl_version_number, i + 1) }

			TrackSelectorDialog(
				title = stringResource(R.string.select_version_title),
				options = versionNames,
				selectedIndex = uiState.selectedMediaSourceIndex,
				onSelect = { which ->
					viewModel.setSelectedMediaSource(which)
					showVersionDialog = false
				},
				onDismiss = { showVersionDialog = false },
			)
		}
	}

	@Composable
	private fun MetadataSection(
		item: BaseItemDto,
		uiState: ItemDetailsUiState,
	) {
		val metaItems = mutableListOf<Pair<String, String>>()

		val genres = item.genres ?: emptyList()
		if (genres.isNotEmpty()) {
			metaItems.add(stringResource(R.string.lbl_genres) to genres.take(3).joinToString(", "))
		}
		if (uiState.directors.isNotEmpty()) {
			metaItems.add(stringResource(R.string.lbl_directors) to uiState.directors.joinToString(", ") { it.name ?: "" })
		}
		if (uiState.writers.isNotEmpty()) {
			metaItems.add(stringResource(R.string.lbl_writers) to uiState.writers.joinToString(", ") { it.name ?: "" })
		}
		val studios = item.studios ?: emptyList()
		if (studios.isNotEmpty()) {
			val studioText = studios.take(5).joinToString(", ") { it.name ?: "" } +
				if (studios.size > 5) " +${studios.size - 5} more" else ""
			metaItems.add(stringResource(R.string.lbl_studios) to studioText)
		}

		if (metaItems.isNotEmpty()) {
			MetadataGroup(items = metaItems)
			Spacer(modifier = Modifier.height(24.dp))
		}
	}

	@Composable
	private fun SeasonsSection(seasons: List<BaseItemDto>) {
		Column {
			SectionHeader(title = stringResource(R.string.lbl_seasons))
			LazyRow(
				horizontalArrangement = Arrangement.spacedBy(16.dp),
				contentPadding = PaddingValues(horizontal = 0.dp),
			) {
				items(seasons, key = { it.id }) { season ->
					SeasonCard(
						name = season.name ?: stringResource(R.string.lbl_seasons),
						imageUrl = getPosterUrl(season),
						isWatched = season.userData?.played == true,
						unplayedCount = season.userData?.unplayedItemCount,
						onClick = {
							navigationRepository.navigate(Destinations.itemDetails(season.id, viewModel.serverId))
						},
						item = season,
					)
				}
			}
		}
	}

	@Composable
	private fun EpisodesHorizontalSection(
		title: String,
		episodes: List<BaseItemDto>,
		currentEpisodeId: UUID,
	) {
		Column {
			SectionHeader(title = title)
			LazyRow(
				horizontalArrangement = Arrangement.spacedBy(16.dp),
				contentPadding = PaddingValues(horizontal = 0.dp),
			) {
				items(episodes, key = { it.id }) { ep ->
					EpisodeCard(
						episodeNumber = ep.indexNumber,
						title = ep.name ?: "",
						runtime = ep.runTimeTicks?.let { formatDuration(it) },
						imageUrl = getPosterUrl(ep),
						progress = ep.userData?.playedPercentage ?: 0.0,
						isCurrent = ep.id == currentEpisodeId,
						isPlayed = ep.userData?.played == true,
						onClick = {
							navigationRepository.navigate(Destinations.itemDetails(ep.id, viewModel.serverId))
						},
					)
				}
			}
		}
	}

	@Composable
	private fun CastSection(cast: List<org.jellyfin.sdk.model.api.BaseItemPerson>) {
		Column {
			SectionHeader(title = stringResource(R.string.lbl_cast_crew))
			LazyRow(
				horizontalArrangement = Arrangement.spacedBy(24.dp),
				contentPadding = PaddingValues(horizontal = 0.dp),
			) {
				items(cast, key = { it.id }) { person ->
					CastCard(
						name = person.name ?: "",
						role = person.role ?: person.type.toString(),
						imageUrl = person.primaryImageTag?.let { tag ->
							viewModel.effectiveApi.imageApi.getItemImageUrl(
								itemId = person.id,
								imageType = ImageType.PRIMARY,
								tag = tag,
								maxHeight = 280,
							)
						},
						onClick = {
							navigationRepository.navigate(Destinations.itemDetails(person.id, viewModel.serverId))
						},
					)
				}
			}
		}
	}

	@Composable
	private fun SectionWithCards(
		title: String,
		items: List<BaseItemDto>,
		isLandscape: Boolean = false,
		isSquare: Boolean = false,
		firstItemFocusRequester: FocusRequester? = null,
		onItemFocused: ((BaseItemDto) -> Unit)? = null,
	) {
		val keys = remember(items) { uniqueKeys(items.map { it.id }) }
		Column {
			SectionHeader(title = title)
			LazyRow(
				horizontalArrangement = Arrangement.spacedBy(16.dp),
				contentPadding = PaddingValues(horizontal = 0.dp),
			) {
				items(items.size, key = { keys[it] }, contentType = { "card" }) { index ->
					val item = items[index]
					val cardModifier = if (index == 0 && firstItemFocusRequester != null)
						Modifier.focusRequester(firstItemFocusRequester)
					else Modifier

					if (isLandscape) {
						LandscapeItemCard(
							title = item.name ?: "",
							imageUrl = getEpisodeThumbnailUrl(item),
							subtitle = item.seriesName,
							onClick = {
								navigationRepository.navigate(Destinations.itemDetails(item.id, viewModel.serverId))
							},
							onFocused = onItemFocused?.let { callback -> { callback(item) } },
							modifier = cardModifier,
							item = item,
						)
					} else {
						SimilarItemCard(
							title = item.name ?: "",
							imageUrl = getPosterUrl(item),
							year = item.productionYear,
							isSquare = isSquare,
							onClick = {
								navigationRepository.navigate(Destinations.itemDetails(item.id, viewModel.serverId))
							},
							onFocused = onItemFocused?.let { callback -> { callback(item) } },
							modifier = cardModifier,
							item = item,
						)
					}
				}
			}
		}
	}

	@OptIn(ExperimentalLayoutApi::class)
	@Composable
	private fun CollectionItemsGrid(
		items: List<BaseItemDto>,
		firstItemFocusRequester: FocusRequester? = null,
	) {
		Column {
			SectionHeader(title = stringResource(R.string.lbl_items_in_collection))
			FlowRow(
				modifier = Modifier.focusGroup(),
				horizontalArrangement = Arrangement.spacedBy(16.dp),
				verticalArrangement = Arrangement.spacedBy(16.dp),
			) {
				items.forEachIndexed { index, item ->
					val cardModifier = if (index == 0 && firstItemFocusRequester != null)
						Modifier.focusRequester(firstItemFocusRequester)
					else Modifier

					SimilarItemCard(
						title = item.name ?: "",
						imageUrl = getPosterUrl(item),
						year = item.productionYear,
						onClick = {
							navigationRepository.navigate(Destinations.itemDetails(item.id, viewModel.serverId))
						},
						modifier = cardModifier,
						item = item,
					)
				}
			}
		}
	}

	@Composable
	private fun SeasonDetailsContent(uiState: ItemDetailsUiState, showBackdrop: Boolean = true) {
		val item = uiState.item ?: return
		val listState = rememberLazyListState()
		val playButtonFocusRequester = remember { FocusRequester() }
		val scrollLockScope = rememberCoroutineScope()
		val episodeKeys = remember(uiState.episodes) { uniqueKeys(uiState.episodes.map { it.id }) }
		val backdropUrl = getBackdropUrl(item)
		val posterUrl = getPosterUrl(item)

		val shouldScrollToTop by scrollToTop
		LaunchedEffect(shouldScrollToTop) {
			if (shouldScrollToTop) {
				listState.scrollToItem(0)
				scrollToTop.value = false
			}
		}

		Box(modifier = Modifier.fillMaxSize()) {
			if (showBackdrop) {
				DetailBackdrop(imageUrl = backdropUrl, blurAmount = userSettingPreferences[UserSettingPreferences.detailsBackgroundBlurAmount])
			}

			LazyColumn(
				state = listState,
				modifier = Modifier.fillMaxSize(),
				contentPadding = PaddingValues(top = 140.dp, start = 100.dp, end = 100.dp, bottom = 80.dp),
			) {
				item {
					Row(
						verticalAlignment = Alignment.Bottom,
						modifier = Modifier.padding(bottom = 24.dp),
					) {
							if (posterUrl != null) {
								Box(modifier = Modifier.width(150.dp)) {
									AsyncImage(
										model = posterUrl,
										contentDescription = null,
										modifier = Modifier
											.fillMaxWidth()
											.background(
												Color.White.copy(alpha = 0.05f),
												JellyfinTheme.shapes.medium,
											),
										contentScale = ContentScale.FillWidth,
									)
								}
								Spacer(modifier = Modifier.width(24.dp))
							}

							Column(modifier = Modifier.padding(bottom = 8.dp)) {
								item.seriesName?.let { seriesName ->
									Text(
										text = seriesName,
										fontSize = 20.sp,
										fontWeight = FontWeight.W500,
										color = Color.White.copy(alpha = 0.6f),
									)
									Spacer(modifier = Modifier.height(4.dp))
								}

								Text(
									text = item.name ?: "",
									fontSize = 38.sp,
									fontWeight = FontWeight.W700,
									color = Color.White,
									lineHeight = 44.sp,
								)

								Spacer(modifier = Modifier.height(4.dp))

								Text(
									text = "${uiState.episodes.size} Episode${if (uiState.episodes.size != 1) "s" else ""}",
									fontSize = 16.sp,
									color = Color.White.copy(alpha = 0.5f),
								)
							}
						}
				}

				if (uiState.episodes.isNotEmpty()) {
					item {
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.focusRestorer(playButtonFocusRequester)
								.onFocusChanged { focusState ->
									if (focusState.hasFocus) {
										scrollLockScope.launch(Dispatchers.Main.immediate) {
											listState.scrollToItem(0)
											listState.scroll(MutatePriority.UserInput) {
												delay(100)
											}
										}
									}
								}
								.onPreviewKeyEvent { event ->
									if (event.type == KeyEventType.KeyDown &&
										(event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
									) {
										scrollLockScope.launch(Dispatchers.Main.immediate) {
											listState.scroll(MutatePriority.UserInput) {
												delay(50)
											}
										}
									}
									false
								},
							horizontalArrangement = Arrangement.Center,
						) {
							Row(
								horizontalArrangement = Arrangement.spacedBy(24.dp),
								modifier = Modifier.focusGroup(),
							) {
								DetailActionButton(
									label = stringResource(R.string.lbl_play),
									icon = ImageVector.vectorResource(R.drawable.ic_play),
									// handlePlay, not play(episode, 0): 0:00 erases a half-watched episode's point (#177)
									onClick = { handlePlay(item, uiState) },
									modifier = Modifier.focusRequester(playButtonFocusRequester),
								)

								DetailActionButton(
									label = if (item.userData?.played == true) {
										stringResource(R.string.lbl_watched)
									} else stringResource(R.string.lbl_unwatched),
									icon = ImageVector.vectorResource(R.drawable.ic_check),
									onClick = { viewModel.toggleWatched() },
									isActive = item.userData?.played == true,
									activeColor = Color(0xFF2196F3),
								)

								DetailActionButton(
									label = stringResource(R.string.lbl_favorite),
									icon = ImageVector.vectorResource(R.drawable.ic_heart),
									onClick = { viewModel.toggleFavorite() },
									isActive = item.userData?.isFavorite == true,
									activeColor = Color(0xFFFF4757),
								)
							}
						}
					}
				}

				item {
					Spacer(modifier = Modifier.height(24.dp))
				}

				items(uiState.episodes.size, key = { episodeKeys[it] }, contentType = { "episode" }) { index ->
					val ep = uiState.episodes[index]
					SeasonEpisodeItem(
						episodeNumber = ep.indexNumber,
						title = ep.name ?: "",
						overview = ep.overview,
						runtime = ep.runTimeTicks?.let { formatDuration(it) },
						imageUrl = getEpisodeThumbnailUrl(ep),
						progress = ep.userData?.playedPercentage ?: 0.0,
						isPlayed = ep.userData?.played == true,
						onClick = {
							navigationRepository.navigate(Destinations.itemDetails(ep.id, viewModel.serverId))
						},
						modifier = Modifier.padding(bottom = 12.dp),
					)
				}
			}
		}

		LaunchedEffect(listState) {
			snapshotFlow {
				listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
			}.collect { (index, offset) ->
				setToolbarVisible(index == 0 && offset < 200)
			}
		}

		LaunchedEffect(item.id) {
			for (attempt in 1..5) {
				delay(if (attempt == 1) 300L else 200L)
				try {
					playButtonFocusRequester.requestFocus()
					delay(16)
					listState.scroll(MutatePriority.UserInput) { scrollBy(0f) }
					listState.scrollToItem(0)
					break
				} catch (_: Exception) {
					// Composable not yet laid out, retry
				}
			}
		}
	}

	@Composable
	private fun PersonDetailsContent(uiState: ItemDetailsUiState, showBackdrop: Boolean = true) {
		val item = uiState.item ?: return
		val listState = rememberLazyListState()
		val filmographyFocusRequester = remember { FocusRequester() }

		val shouldScrollToTop by scrollToTop
		LaunchedEffect(shouldScrollToTop) {
			if (shouldScrollToTop) {
				listState.scrollToItem(0)
				scrollToTop.value = false
			}
		}

		val personMovies = uiState.similar.filter { it.type == BaseItemKind.MOVIE }
		val personSeries = uiState.similar.filter { it.type == BaseItemKind.SERIES }

		val backdropUrls = remember(uiState.similar) {
			uiState.similar
				.mapNotNull { filmItem -> getBackdropUrl(filmItem) }
				.distinct()
				.take(10) // Limit to 10 backdrops
		}

		var currentBackdropIndex by remember { mutableStateOf(0) }
		var focusedBackdropUrl by remember { mutableStateOf<String?>(null) }

		LaunchedEffect(backdropUrls) {
			if (backdropUrls.size > 1) {
				while (true) {
					delay(8000)
					if (focusedBackdropUrl == null) {
						currentBackdropIndex = (currentBackdropIndex + 1) % backdropUrls.size
					}
				}
			}
		}

		Box(modifier = Modifier.fillMaxSize()) {
			if (showBackdrop && backdropUrls.isNotEmpty()) {
				val displayUrl = focusedBackdropUrl ?: backdropUrls.getOrNull(currentBackdropIndex)
				Crossfade(
					targetState = displayUrl,
					animationSpec = tween(1000),
					label = "person_backdrop_slideshow"
				) { backdropUrl ->
					if (backdropUrl != null) {
						AsyncImage(
							model = backdropUrl,
							contentDescription = null,
							modifier = Modifier
								.fillMaxSize()
								.graphicsLayer { alpha = 0.6f },
							contentScale = ContentScale.Crop,
						)
						Box(
							modifier = Modifier
								.fillMaxSize()
								.background(
									brush = androidx.compose.ui.graphics.Brush.verticalGradient(
										colors = listOf(
											Color.Black.copy(alpha = 0.3f),
											Color.Black.copy(alpha = 0.6f),
										),
									)
								)
						)
					}
				}
			} else if (showBackdrop) {
				Box(
					modifier = Modifier
						.fillMaxSize()
						.background(
							brush = androidx.compose.ui.graphics.Brush.linearGradient(
								colors = listOf(
									Color(0xFF1A1A2E),
									Color(0xFF16213E),
									Color(0xFF0F3460),
								),
							)
						)
				)
			}

			LazyColumn(
				state = listState,
				modifier = Modifier.fillMaxSize(),
				contentPadding = PaddingValues(top = 100.dp, start = 48.dp, end = 48.dp, bottom = 80.dp),
			) {
				item {
					Row(
						modifier = Modifier.padding(bottom = 24.dp).focusable(),
					) {
							Box(modifier = Modifier.width(160.dp)) {
								val personPhotoUrl = getPosterUrl(item)
								if (personPhotoUrl != null) {
									AsyncImage(
										model = personPhotoUrl,
										contentDescription = item.name,
										modifier = Modifier
											.fillMaxWidth()
											.height(240.dp)
											.background(
												Color.White.copy(alpha = 0.05f),
												JellyfinTheme.shapes.medium,
											),
										contentScale = ContentScale.Crop,
									)
								} else {
									Box(
										modifier = Modifier
											.fillMaxWidth()
											.height(240.dp)
											.background(
												Color.White.copy(alpha = 0.08f),
												JellyfinTheme.shapes.medium,
											),
										contentAlignment = Alignment.Center,
									) {
										Text(
											text = item.name?.firstOrNull()?.toString() ?: "",
											fontSize = 48.sp,
											color = Color.White.copy(alpha = 0.25f),
										)
									}
								}
							}

							Spacer(modifier = Modifier.width(32.dp))

							Column(modifier = Modifier.weight(1f)) {
								Text(
									text = item.name ?: "",
									fontSize = 36.sp,
									fontWeight = FontWeight.W700,
									color = Color.White,
									lineHeight = 40.sp,
								)

								Spacer(modifier = Modifier.height(8.dp))

								item.premiereDate?.let { birthDate ->
									val age = java.time.temporal.ChronoUnit.YEARS.between(
										birthDate,
										item.endDate ?: java.time.LocalDateTime.now(),
									)
									val formatter = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG)
									Text(
										text = stringResource(R.string.person_birthday_and_age,birthDate.toLocalDate().format(formatter), age),
										fontSize = 18.sp,
										color = Color.White.copy(alpha = 0.7f),
									)
									Spacer(modifier = Modifier.height(4.dp))
								}

								item.productionLocations?.firstOrNull()?.let { birthPlace ->
									Text(
										text = birthPlace,
										fontSize = 18.sp,
										color = Color.White.copy(alpha = 0.7f),
									)
									Spacer(modifier = Modifier.height(8.dp))
								}

								item.overview?.let { overview ->
									Text(
										text = overview,
										fontSize = 18.sp,
										color = Color.White.copy(alpha = 0.8f),
										lineHeight = 26.sp,
										maxLines = 4,
										overflow = TextOverflow.Ellipsis,
									)
								}
							}
						}
					}

				if (personMovies.isNotEmpty()) {
					item {
						SectionWithCards(
							title = stringResource(R.string.lbl_movies_count, personMovies.size),
							items = personMovies,
							firstItemFocusRequester = filmographyFocusRequester,
							onItemFocused = { focusItem -> focusedBackdropUrl = getBackdropUrl(focusItem) },
						)
					}
				}
				if (personSeries.isNotEmpty()) {
					item {
						Spacer(modifier = Modifier.height(24.dp))
						SectionWithCards(
							title = stringResource(R.string.lbl_series_count, personSeries.size),
							items = personSeries,
							onItemFocused = { focusItem -> focusedBackdropUrl = getBackdropUrl(focusItem) },
							firstItemFocusRequester = if (personMovies.isEmpty()) filmographyFocusRequester else null,
						)
					}
				}
			}
		}

		LaunchedEffect(listState) {
			snapshotFlow {
				listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
			}.collect { (index, offset) ->
				setToolbarVisible(index == 0 && offset < 200)
			}
		}

		LaunchedEffect(Unit) {
			for (attempt in 1..5) {
				delay(if (attempt == 1) 300L else 200L)
				try {
					filmographyFocusRequester.requestFocus()
					break
				} catch (_: Exception) {
					// Composable not yet laid out, retry
				}
			}
		}
	}

	private fun getBackdropUrl(item: BaseItemDto, maxWidth: Int = DETAILS_BACKDROP_WIDTH): String? {
		// Try item's own backdrop first, then fall back to parent's backdrop
		val backdropImage = item.itemBackdropImages.firstOrNull()
			?: item.parentBackdropImages.firstOrNull()
		return backdropImage?.getUrl(
			viewModel.effectiveApi,
			maxWidth = maxWidth,
		)
	}

	private fun getPosterUrl(item: BaseItemDto): String? {
		return when {
			item.type == BaseItemKind.EPISODE || item.hasLandscapeArtwork() -> {
				val thumbImage = item.itemImages[ImageType.THUMB]
				val primaryImage = item.itemImages[ImageType.PRIMARY]
				// Sized by width, not height: this artwork is wider than it is
				// tall, so maxHeight would ask for a needlessly large image.
				(thumbImage ?: primaryImage)?.getUrl(viewModel.effectiveApi, maxWidth = 500)
			}
			item.type == BaseItemKind.SEASON -> {
				val seasonImage = item.itemImages[ImageType.PRIMARY]
				val fallback = seasonImage ?: item.seriesPrimaryImage
				fallback?.getUrl(viewModel.effectiveApi, maxHeight = 600)
			}
			else -> {
				item.itemImages[ImageType.PRIMARY]?.getUrl(viewModel.effectiveApi, maxHeight = 600)
			}
		}
	}

	/**
	 * Whether this item's own artwork is wider than it is tall.
	 *
	 * Jellyfin reports the Primary image's aspect ratio, so 16:9 content is
	 * recognised from the image itself rather than from a list of item types
	 * that happen to have landscape art.
	 */
	private fun BaseItemDto.hasLandscapeArtwork(): Boolean =
		(primaryImageAspectRatio ?: 0.0) > 1.2

	private fun getLogoUrl(item: BaseItemDto): String? {
		val logoImage = item.getLogoImage()
		return logoImage?.getUrl(viewModel.effectiveApi, maxWidth = 400)
	}

	private fun getEpisodeThumbnailUrl(ep: BaseItemDto): String? {
		val primaryImage = ep.itemImages[ImageType.PRIMARY]
		return primaryImage?.getUrl(viewModel.effectiveApi, maxWidth = 400)
	}

	private fun formatDuration(ticks: Long): String {
		val totalMinutes = (ticks / 10_000_000 / 60).toInt()
		val hours = totalMinutes / 60
		val minutes = totalMinutes % 60
		return if (hours > 0)
				getString(R.string.duration_format_hours_minutes, hours, minutes)
			else getString(R.string.duration_format_minutes, minutes)
	}

	private fun getEndsAt(ticks: Long): String {
		val endTime = java.util.Date(System.currentTimeMillis() + ticks / 10_000)
		val timeFormat = android.text.format.DateFormat.getTimeFormat(requireContext())
		return timeFormat.format(endTime)
	}

	/**
	 * Launch playback using the same flow as the old FullDetailsFragment:
	 * getItemsToPlay() expands the queue (following episodes, intros for movies)
	 * then PlaybackLauncher.launch() navigates to the player.
	 * Position is in milliseconds.
	 */
	private fun play(item: BaseItemDto, positionMs: Int, shuffle: Boolean) {
		playbackHelper.getItemsToPlay(
			requireContext(),
			item,
			positionMs == 0 && item.type == BaseItemKind.MOVIE,
			shuffle,
			object : Response<List<BaseItemDto>>(lifecycle) {
				override fun onResponse(response: List<BaseItemDto>) {
					if (!isActive) return
					if (response.isEmpty()) {
						Timber.e("No items to play - ignoring play request.")
						return
					}
					playbackLauncher.launch(requireContext(), response, positionMs, false, 0, shuffle)
				}
			}
		)
	}

	private fun saveSelectedMediaSource(item: BaseItemDto) {
		val index = viewModel.uiState.value.selectedMediaSourceIndex
		val sourceId = item.mediaSources?.getOrNull(index)?.id
		if (sourceId != null && index > 0) {
			trackSelector.setSelectedMediaSource(item.id.toString(), sourceId)
		}
	}

	private fun handlePlay(item: BaseItemDto, uiState: ItemDetailsUiState) {
		// Series and season Play pick an episode and start it at its own resume point:
		// starting a half-watched episode at 0:00 makes the server erase that point (#78).
		val prerollSeconds = userPreferences[UserPreferences.resumeSubtractDuration].toIntOrNull() ?: 0
		when (item.type) {
			BaseItemKind.SERIES, BaseItemKind.SEASON -> {
				val episode = playEpisode(item, uiState)
				if (episode != null) {
					play(episode, resumeStartMs(episode, prerollSeconds), false)
				} else if (item.type == BaseItemKind.SERIES) {
					playSeries(item)
				}
			}
			else -> {
				saveSelectedMediaSource(item)
				play(item, 0, false)
			}
		}
	}

	private fun handleResume(item: BaseItemDto) {
		saveSelectedMediaSource(item)
		val prerollSeconds = userPreferences[UserPreferences.resumeSubtractDuration].toIntOrNull() ?: 0
		play(item, resumeStartMs(item, prerollSeconds), false)
	}

	private fun handleShuffle(item: BaseItemDto) {
		play(item, 0, true)
	}

	private var seriesPlayJob: Job? = null

	/** Play pressed before the page knows the episode to continue with (or it couldn't load it). */
	private fun playSeries(series: BaseItemDto) {
		// One lookup per press; a second press while it runs is ignored
		if (seriesPlayJob?.isActive == true) return

		seriesPlayJob = lifecycleScope.launch {
			try {
				// A failed Next Up lookup falls back to the first episode instead of doing nothing
				val toContinue = try {
					viewModel.findEpisodeToContinue(series.id)
				} catch (e: CancellationException) {
					throw e
				} catch (e: Exception) {
					Timber.w(e, "Failed to find the episode to continue for series ${series.id}")
					null
				}
				val episode = toContinue ?: withContext(Dispatchers.IO) {
					viewModel.effectiveApi.tvShowsApi.getEpisodes(
						seriesId = series.id,
						isMissing = false,
						limit = 1,
						fields = ItemRepository.itemFields,
					).content
				}.items.firstOrNull()
				if (episode != null) {
					val prerollSeconds = userPreferences[UserPreferences.resumeSubtractDuration].toIntOrNull() ?: 0
					play(episode, resumeStartMs(episode, prerollSeconds), false)
				} else {
					Timber.w("No episodes found for series ${series.id}")
				}
			} catch (e: ApiClientException) {
				Timber.e(e, "Failed to get the episode to play for series ${series.id}")
			}
		}
	}

	private var trailerJob: Job? = null

	private fun playTrailers(item: BaseItemDto) {
		val localTrailerCount = item.localTrailerCount ?: 0
		// One lookup per press; a second press while it runs is ignored
		if (trailerJob?.isActive == true) return

		// The lookup belongs to this page's view: leaving it (Back, or opening another screen,
		// which only detaches this fragment) cancels it, and nothing opens once the page is no
		// longer in front, where the trailer used to start over the next screen (#45).
		if (localTrailerCount < 1) {
			// External trailer: a YouTube trailer plays in the in-app player, which resolves its
			// stream (and says so if it can't). Only an item with no YouTube trailer at all goes
			// to another app; a failed lookup used to send the user to the YouTube app (#45).
			trailerJob = viewLifecycleOwner.lifecycleScope.launch {
				val trailerInfo = try {
					TrailerResolver.resolveTrailerIdFromItem(item)
				} catch (e: CancellationException) {
					throw e
				} catch (e: Exception) {
					Timber.w(e, "Failed to read the trailer of ${item.name}")
					null
				}
				if (!trailerMayOpen(lifecycle.currentState)) return@launch

				if (trailerInfo?.youtubeVideoId != null) {
					val segmentsJson = trailerInfo.segments.joinToString(",", "[", "]") { seg ->
						"""{"start":${seg.startTime},"end":${seg.endTime},"category":"${seg.category}","action":"${seg.actionType}"}"""
					}
					navigationRepository.navigate(Destinations.trailerPlayer(
						videoId = trailerInfo.youtubeVideoId,
						startSeconds = trailerInfo.startSeconds,
						segmentsJson = segmentsJson,
					))
					return@launch
				}

				// No YouTube trailer: open the trailer's link in an app that can play it
				try {
					val intent = getExternalTrailerIntent(requireContext(), item)
					if (intent != null) {
						startActivity(Intent.createChooser(intent, getString(R.string.lbl_play_trailers)))
					} else {
						Toast.makeText(requireContext(), getString(R.string.no_player_message), Toast.LENGTH_LONG).show()
					}
				} catch (e: ActivityNotFoundException) {
					Timber.w(e, "Unable to open external trailer")
					Toast.makeText(requireContext(), getString(R.string.no_player_message), Toast.LENGTH_LONG).show()
				}
			}
		} else {
			// Local trailer
			trailerJob = viewLifecycleOwner.lifecycleScope.launch {
				try {
					val trailers = withContext(Dispatchers.IO) {
						viewModel.effectiveApi.userLibraryApi.getLocalTrailers(itemId = item.id).content
					}
					if (!trailerMayOpen(lifecycle.currentState)) return@launch
					if (trailers.isNotEmpty()) {
						val trailerIds = trailers.map { it.id }
						playbackHelper.retrieveAndPlay(trailerIds, false, null, null, requireContext())
					}
				} catch (e: ApiClientException) {
					Timber.e(e, "Error retrieving trailers for playback")
					Toast.makeText(requireContext(), getString(R.string.msg_video_playback_error), Toast.LENGTH_LONG).show()
				}
			}
		}
	}

	/**
	 * "This plays a different film": which film is it really? Tentacle ranks
	 * candidates by the stream's real length; picking one moves the copy there.
	 * Removing it (and blocking the stream) is the fallback — two presses.
	 */
	@Composable
	private fun FixMatchDialog(item: BaseItemDto, onDismiss: () -> Unit) {
		val tmdbId = item.providerIds?.get("Tmdb")?.toIntOrNull() ?: return
		val scope = rememberCoroutineScope()
		var data by remember { mutableStateOf<org.jellyfin.androidtv.data.repository.FixMatchSuggestions?>(null) }
		var loading by remember { mutableStateOf(true) }
		var busy by remember { mutableStateOf(false) }
		var armed by remember { mutableStateOf(false) }
		var status by remember { mutableStateOf<String?>(null) }
		val firstFocus = remember { FocusRequester() }
		// Stills from the stream, fetched only on request (it opens a provider connection).
		var frames by remember { mutableStateOf<List<Pair<Int, androidx.compose.ui.graphics.ImageBitmap>>>(emptyList()) }
		var framesState by remember { mutableStateOf<String?>(null) }

		LaunchedEffect(tmdbId) {
			data = tentacleRepository.fixMatchSuggestions(tmdbId)
			loading = false
		}
		LaunchedEffect(loading) { if (!loading) runCatching { firstFocus.requestFocus() } }
		LaunchedEffect(armed) {
			if (armed) {
				kotlinx.coroutines.delay(5_000)
				armed = false
			}
		}

		fun done(message: String, removed: Boolean) {
			Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
			onDismiss()
			// Only a removed copy leaves the home rows; a fixed one stays (same item, right film)
			if (removed) dataRefreshService.lastDeletedItemId = item.id
			if (navigationRepository.canGoBack) navigationRepository.goBack()
			else navigationRepository.navigate(Destinations.home)
		}

		Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
			Box(
				modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)),
				contentAlignment = Alignment.Center,
			) {
				Column(
					modifier = Modifier
						.fillMaxWidth(0.62f)
						.fillMaxHeight(0.86f)
						.clip(RoundedCornerShape(16.dp))
						.background(Color(0xFF1a1a2e))
						.padding(28.dp),
				) {
					Text("Which movie is this really?", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
					Spacer(modifier = Modifier.height(6.dp))
					val actual = data?.actualMinutes
					val langs = data?.audioLanguages.orEmpty()
					val clues = listOfNotNull(
						actual?.let { "it plays $it minutes" },
						langs.singleOrNull()?.let { "its audio is ${it.name}" },
					)
					Text(
						"Your IPTV provider labelled this stream \"${item.name}\", but it plays something else. " +
							if (clues.isNotEmpty()) "Clues: ${clues.joinToString(", ")} \u2014 films that fit are listed first."
							else "Pick the film it really is.",
						fontSize = 14.sp, color = Color.White.copy(alpha = 0.65f),
					)
					Spacer(modifier = Modifier.height(12.dp))
					if (frames.isNotEmpty()) {
						Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
							frames.forEach { (minutes, bitmap) ->
								Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
									androidx.compose.foundation.Image(
										bitmap = bitmap, contentDescription = null,
										modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(Color.Black),
										contentScale = ContentScale.Crop,
									)
									Text("$minutes min", fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f))
								}
							}
						}
						Spacer(modifier = Modifier.height(12.dp))
					} else if (framesState != null) {
						Text(framesState!!, fontSize = 13.sp, color = Color.White.copy(alpha = 0.5f))
						Spacer(modifier = Modifier.height(12.dp))
					}

					val candidates = data?.candidates.orEmpty()
					Box(modifier = Modifier.weight(1f)) {
						when {
							loading -> Text("Looking for likely matches\u2026", color = Color.White.copy(alpha = 0.5f))
							candidates.isEmpty() -> Text(
								"No likely matches found. Search for it in the Jellyfin web app, or remove it below.",
								color = Color.White.copy(alpha = 0.5f),
							)
							else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
								items(candidates.size) { i ->
									val c = candidates[i]
									val fits = c.runtimeMatches || c.languageMatches
									var focused by remember { mutableStateOf(false) }
									Row(
										modifier = Modifier
											.fillMaxWidth()
											.then(if (i == 0) Modifier.focusRequester(firstFocus) else Modifier)
											.onFocusChanged { focused = it.isFocused }
											.clip(RoundedCornerShape(10.dp))
											.background(if (focused) Color(0x556D5FE6) else Color(0x14FFFFFF))
											.clickable(enabled = !busy) {
												busy = true
												status = "Fixing\u2026"
												scope.launch {
													val r = tentacleRepository.fixMatch(tmdbId, c.tmdbId)
													busy = false
													if (r.ok) done(r.message ?: "Fixed: ${c.title}", removed = org.jellyfin.androidtv.data.repository.fixMatchRemovedItem(r)) else status = r.detail ?: "Failed"
												}
											}
											.padding(10.dp),
										horizontalArrangement = Arrangement.spacedBy(14.dp),
										verticalAlignment = Alignment.CenterVertically,
									) {
										Box(modifier = Modifier.width(46.dp).height(69.dp).clip(RoundedCornerShape(6.dp)).background(Color(0x22FFFFFF))) {
											if (c.posterPath != null) {
												AsyncImage(model = "https://image.tmdb.org/t/p/w92${c.posterPath}", contentDescription = c.title,
													modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
											}
										}
										Column {
											Text(c.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
											Text(
												listOfNotNull(c.year, c.runtime?.let { "$it min" }, c.languageName).joinToString(" \u00b7 ") +
													(if (c.runtimeMatches) "   \u2713 same length" else "") +
													(if (c.languageMatches) "   \u2713 same language" else "") +
													(if (c.inLibrary) "   already in library" else ""),
												fontSize = 13.sp,
												color = if (fits) Color(0xFF50BE82) else Color.White.copy(alpha = 0.6f),
											)
										}
									}
								}
							}
						}
					}

					status?.let {
						Spacer(modifier = Modifier.height(8.dp))
						Text(it, fontSize = 14.sp, color = Color(0xFFF87171))
					}
					Spacer(modifier = Modifier.height(14.dp))
					Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
						if (frames.isEmpty()) {
							org.jellyfin.androidtv.ui.base.button.Button(
								onClick = {
									if (framesState == "Grabbing pictures from the stream\u2026") return@Button
									framesState = "Grabbing pictures from the stream\u2026"
									scope.launch {
										val r = tentacleRepository.fixMatchFrames(tmdbId)
										val decoded = r.frames.mapNotNull { f -> decodeDataUri(f.image)?.let { f.atMinutes to it } }
										frames = decoded
										framesState = if (decoded.isEmpty()) r.detail ?: "Couldn't grab pictures from the stream" else null
									}
								},
								enabled = !busy,
							) { Text("Not sure? Show pictures") }
						}
						org.jellyfin.androidtv.ui.base.button.Button(onClick = onDismiss) { Text("Leave it for now") }
						org.jellyfin.androidtv.ui.base.button.Button(
							onClick = {
								if (busy) return@Button
								if (!armed) { armed = true; return@Button }
								armed = false
								busy = true
								scope.launch {
									val r = tentacleRepository.reportWrongMovie(tmdbId)
									busy = false
									if (r.ok) done(r.message ?: "Removed the wrong copy", removed = true) else status = r.detail ?: "Failed"
								}
							},
							enabled = !busy,
							colors = org.jellyfin.androidtv.ui.base.button.ButtonDefaults.colors(
								containerColor = if (armed) Color(0xFFDC2626) else Color(0x33EF4444),
								contentColor = Color.White,
								focusedContainerColor = Color(0xFFEF4444),
								focusedContentColor = Color.White,
							),
						) { Text(if (armed) "Press again: remove it and block the stream" else "None of these \u2014 remove it") }
					}
				}
			}
		}
	}

	private fun decodeDataUri(uri: String): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
		val bytes = android.util.Base64.decode(uri.substringAfter("base64,"), android.util.Base64.DEFAULT)
		android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
	}.getOrNull()

	private fun confirmReplaceCopy(item: BaseItemDto, target: Pair<String, Int>) {
		val isEpisode = item.type == BaseItemKind.EPISODE
		val label = if (isEpisode) {
			"${item.seriesName.orEmpty()} S%02dE%02d".format(item.parentIndexNumber ?: 0, item.indexNumber ?: 0)
		} else item.name.orEmpty()
		android.app.AlertDialog.Builder(requireContext())
			.setTitle("Get another copy?")
			.setMessage("For a bad copy of $label: wrong language, burned-in subtitles, broken audio or a fake.\n\n" +
				"The current file is deleted, the release it came from is blocked so it isn't downloaded again, " +
				"and a different one is searched for.")
			.setNegativeButton(R.string.lbl_cancel, null)
			.setPositiveButton("Get another copy") { _, _ ->
				lifecycleScope.launch {
					val r = tentacleRepository.replaceCopy(target.first, target.second,
						if (isEpisode) item.parentIndexNumber else null, if (isEpisode) item.indexNumber else null)
					Toast.makeText(requireContext(), r.message ?: r.detail ?: if (r.ok) "Getting another copy" else "Failed",
						Toast.LENGTH_LONG).show()
					if (r.ok) {
						dataRefreshService.lastDeletedItemId = item.id
						if (navigationRepository.canGoBack) navigationRepository.goBack()
						else navigationRepository.navigate(Destinations.home)
					}
				}
			}
			.show()
	}

	/** What Jellyfin knows about the stream without opening it: "1080p · 3.5 Mbps", or null. */
	private fun streamQuality(item: BaseItemDto): String? {
		val streams = item.mediaSources?.firstOrNull()?.mediaStreams ?: item.mediaStreams ?: return null
		val video = streams.firstOrNull { it.type == org.jellyfin.sdk.model.api.MediaStreamType.VIDEO } ?: return null
		return streamQualityLabel(video.width, video.height, video.bitRate ?: item.mediaSources?.firstOrNull()?.bitrate)
	}

	private fun showBetterCopy(item: BaseItemDto, detail: DiscoverDetail, onAsked: () -> Unit) {
		val tmdbId = detail.tmdbId.takeIf { it > 0 } ?: item.providerIds?.get("Tmdb")?.toIntOrNull() ?: return
		val quality = streamQuality(item)
		val ask = detail.requestMode == "ask"
		android.app.AlertDialog.Builder(requireContext())
			.setTitle("Get a better copy")
			.setMessage("${item.name.orEmpty()} plays from the provider's stream" +
				(if (quality != null) " ($quality)." else " (its quality isn't known until someone plays it).") +
				"\n\nA download is searched for at the quality you pick. The stream keeps playing until it's in; " +
				"then the download takes its place, with your progress, and is kept." +
				(if (ask) " Your request waits for ${detail.approver ?: "an admin"} first." else ""))
			.setNegativeButton(R.string.lbl_cancel, null)
			.setPositiveButton("Pick the quality") { _, _ ->
				lifecycleScope.launch {
					val profiles = tentacleRepository.getRadarrProfiles()
					val default = profiles.firstOrNull { it.isDefault }
					val choices = listOf<Int?>(null) + profiles.filter { !it.isDefault }.map { it.id }
					val names = listOf(if (default != null) "Default \u2014 ${default.name}" else "Default") +
						profiles.filter { !it.isDefault }.map { it.name }
					android.app.AlertDialog.Builder(requireContext())
						.setTitle("Quality")
						.setItems(names.toTypedArray()) { _, which ->
							lifecycleScope.launch {
								val r = tentacleRepository.addToRadarr(tmdbId, choices[which], betterCopy = true)
								val text = when {
									r.error != null -> r.error
									r.pending > 0 -> r.detail ?: "Request sent"
									r.added > 0 || r.alreadyExists > 0 -> "Looking for a better copy. The stream plays until it's in."
									else -> r.detail ?: "Radarr didn't take it"
								}
								if (r.error == null && (r.pending > 0 || r.added > 0 || r.alreadyExists > 0)) onAsked()
								Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()
							}
						}
						.setNegativeButton(R.string.lbl_cancel, null)
						.show()
				}
			}
			.show()
	}

	private fun confirmDeleteItem(item: BaseItemDto) {
		android.app.AlertDialog.Builder(requireContext())
			.setTitle(R.string.item_delete_confirm_title)
			.setMessage(R.string.item_delete_confirm_message)
			.setNegativeButton(R.string.lbl_no, null)
			.setPositiveButton(R.string.lbl_delete) { _, _ ->
				deleteItem(item)
			}
			.show()
	}

	private var deleteJob: Job? = null

	private fun deleteItem(item: BaseItemDto) {
		if (deleteJob?.isActive == true) return
		val tmdbId = item.providerIds?.get("Tmdb")?.toIntOrNull()
		val mediaType = if (item.type == org.jellyfin.sdk.model.api.BaseItemKind.MOVIE) "movie" else "series"
		val appContext = requireContext().applicationContext
		val title = item.name.orEmpty()
		val api = viewModel.effectiveApi

		// Wait for the answer, as the web client does: going back at once showed "deleted" before
		// anything was deleted, and an answer that came after the page was gone was lost (#69).
		// The delete runs in the app's scope, so leaving the page doesn't cancel it.
		Toast.makeText(appContext, "Deleting $title\u2026", Toast.LENGTH_SHORT).show()
		deleteJob = appScope.launch {
			// Tentacle handles full cleanup (Radarr/Sonarr, Jellyfin, DB, playlists)
			val outcome = if (tmdbId != null) {
				tentacleRepository.deleteLibraryItem(mediaType, tmdbId, item.id.toString())
			} else {
				try {
					withContext(Dispatchers.IO) { api.libraryApi.deleteItem(itemId = item.id) }
					DeleteOutcome.Deleted
				} catch (e: ApiClientException) {
					Timber.e(e, "Failed to delete item ${item.name} (id=${item.id})")
					DeleteOutcome.Failed
				}
			}
			Toast.makeText(appContext, deleteOutcomeMessage(title, outcome, appContext.getString(R.string.item_deleted, title)), Toast.LENGTH_LONG).show()
			if (outcome == DeleteOutcome.Deleted) {
				dataRefreshService.lastDeletedItemId = item.id
				if (isResumed) {
					if (navigationRepository.canGoBack) navigationRepository.goBack()
					else navigationRepository.navigate(Destinations.home)
				}
			}
		}
	}
}

/**
 * The episode series or season Play starts: the one to continue the series with, or the season's first
 * unfinished episode (its first one when all are watched). Null when there is none loaded.
 */
internal fun playEpisode(item: BaseItemDto, uiState: ItemDetailsUiState): BaseItemDto? = when (item.type) {
	BaseItemKind.SERIES -> uiState.nextUp.firstOrNull()
	BaseItemKind.SEASON -> uiState.episodes.firstOrNull { !(it.userData?.played ?: false) } ?: uiState.episodes.firstOrNull()
	else -> null
}

/**
 * The episode a series continues with: the half-watched one when nothing was finished after it,
 * else the series' [nextUp]. Marking earlier episodes as watched counts as finishing them now, so
 * a [nextUp] before the half-watched one doesn't take its place. Neither does none at all.
 */
internal fun episodeToContinue(halfWatched: BaseItemDto?, finished: BaseItemDto?, nextUp: BaseItemDto?): BaseItemDto? {
	if (halfWatched == null || finished == null) return halfWatched ?: nextUp
	if (nextUp == null || nextUp.isBefore(halfWatched)) return halfWatched
	val watchedAt = halfWatched.userData?.lastPlayedDate ?: return nextUp
	val finishedAt = finished.userData?.lastPlayedDate ?: return nextUp
	return if (watchedAt > finishedAt) halfWatched else nextUp
}

/** Whether this episode comes before [other] in the series. False when a number is missing. */
private fun BaseItemDto.isBefore(other: BaseItemDto): Boolean {
	val season = parentIndexNumber ?: return false
	val otherSeason = other.parentIndexNumber ?: return false
	if (season != otherSeason) return season < otherSeason
	return (indexNumber ?: return false) < (other.indexNumber ?: return false)
}

/** Where an item resumes: its saved position minus the preroll, never below 0. */
internal fun resumeStartMs(item: BaseItemDto, prerollSeconds: Int): Int {
	val positionMs = ((item.userData?.playbackPositionTicks ?: 0L) / 10_000).toInt()
	return maxOf(positionMs - prerollSeconds * 1000, 0)
}
