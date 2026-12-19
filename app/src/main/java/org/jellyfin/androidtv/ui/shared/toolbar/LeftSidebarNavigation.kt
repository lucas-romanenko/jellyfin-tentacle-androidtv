package org.jellyfin.androidtv.ui.shared.toolbar

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.data.model.AggregatedLibrary
import org.jellyfin.androidtv.data.repository.HomeVersionTracker
import org.jellyfin.androidtv.data.repository.MultiServerRepository
import org.jellyfin.androidtv.data.repository.TentacleRepository
import org.jellyfin.androidtv.data.repository.ToolbarButton
import org.jellyfin.androidtv.data.repository.UserViewsRepository
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.constant.ClockBehavior
import org.jellyfin.androidtv.ui.base.Icon
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.focusBorderColor
import org.jellyfin.androidtv.ui.itemhandling.ItemLauncher
import org.jellyfin.androidtv.ui.navigation.ActivityDestinations
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.MediaManager
import org.jellyfin.androidtv.ui.playback.ThemeMusicPlayer
import org.jellyfin.androidtv.ui.settings.compat.SettingsViewModel
import org.jellyfin.androidtv.ui.shuffle.ShuffleManager
import org.jellyfin.androidtv.ui.shuffle.ShuffleOptionsDialog
import org.jellyfin.androidtv.ui.syncplay.SyncPlayDialog
import org.jellyfin.androidtv.ui.syncplay.SyncPlayViewModel
import org.jellyfin.androidtv.util.apiclient.getUrl
import org.jellyfin.androidtv.util.apiclient.primaryImage
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.CollectionType
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinActivityViewModel
import androidx.compose.ui.res.stringResource
import java.util.UUID

@Composable
fun LeftSidebarNavigation(
	activeButton: NavbarActiveButton = NavbarActiveButton.None,
	activeLibraryId: UUID? = null,
) {
	val activity = LocalActivity.current
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	val userPreferences = koinInject<UserPreferences>()
	val userRepository = koinInject<UserRepository>()
	val sessionRepository = koinInject<SessionRepository>()
	val mediaManager = koinInject<MediaManager>()
	val api = koinInject<ApiClient>()
	val settingsViewModel = koinActivityViewModel<SettingsViewModel>()
	val settingsClosedCounter by settingsViewModel.settingsClosedCounter.collectAsState()
	val tentacleRepository = koinInject<TentacleRepository>()

	// User image - same pattern as Navbar
	val currentUser by remember { userRepository.currentUser.filterNotNull() }.collectAsState(null)
	val userImageUrl = remember(currentUser) { currentUser?.primaryImage?.getUrl(api) }

	// Fetch toolbar config from Tentacle plugin (same pattern as Navbar.kt).
	// Start with the documented defaults so the sidebar is never empty while loading
	// or if the fetch fails. A successful non-empty response replaces them.
	val sessionToolbar = remember { tentacleRepository.lastToolbar }
	var toolbarButtons by remember { mutableStateOf(sessionToolbar?.buttons?.takeIf { it.isNotEmpty() } ?: DEFAULT_TOOLBAR_BUTTONS) }
	var toolbarRefreshKey by remember { mutableIntStateOf(0) }
	// The home version of the buttons shown (0: unknown, an older plugin).
	var shownToolbarVersion by remember { mutableLongStateOf(sessionToolbar?.homeVersion ?: 0L) }
	val homeVersionTracker = koinInject<HomeVersionTracker>()
	LaunchedEffect(toolbarRefreshKey) {
		// A new screen's sidebar with this session's toolbar still current: no request (M9).
		if (toolbarRefreshKey == 0 && toolbarIsCurrent(sessionToolbar, homeVersionTracker.known.value)) return@LaunchedEffect
		repeat(3) { attempt ->
			val toolbar = tentacleRepository.fetchToolbar()
			// An empty list means the user has no Tentacle home config yet (a new user, or one
			// Tentacle has not written a config for) — not "hide every button". Applying it
			// removed Search and Libraries, so such a user could not search or browse at all.
			if (toolbar != null) {
				if (toolbar.buttons.isNotEmpty()) toolbarButtons = toolbar.buttons
				shownToolbarVersion = toolbar.homeVersion
				homeVersionTracker.noteVersion(toolbar.homeVersion)
				return@LaunchedEffect
			}
			if (attempt < 2) delay(3_000)
		}
		// All attempts failed — leave the default button set in place.
	}

	val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
	// Toolbar changes made in Tentacle (androidtv audit H2, H3). SocketHandler hears every push,
	// also while this screen isn't in front, and keeps the newest home version; the navbar
	// asks again when it comes back into view (the toolbar answer carries the version), when
	// it hears of a newer version, and when the WebSocket reconnects.
	LaunchedEffect(lifecycleOwner) {
		var firstResume = true
		lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
			if (!firstResume) toolbarRefreshKey++
			firstResume = false
			launch {
				homeVersionTracker.known.collect { version ->
					if (version > 0 && version != shownToolbarVersion) toolbarRefreshKey++
				}
			}
			launch { homeVersionTracker.reconnects.collect { toolbarRefreshKey++ } }
			// A change without a version (an older plugin, a library scan): ask again, as before.
			// Coalesce bursts: the backend fires LibraryChanged on every playlist mutation.
			homeVersionTracker.changes
				.filter { it.push == null }
				.debounce(1000)
				.collect {
					toolbarRefreshKey++
				}
		}
	}

	// Local preferences that are NOT controlled by Tentacle toolbar config
	var shuffleContentType by remember { mutableStateOf("both") }
	var enableMultiServer by remember { mutableStateOf(false) }
	var clockBehavior by remember { mutableStateOf(ClockBehavior.ALWAYS) }

	LaunchedEffect(settingsClosedCounter) {
		enableMultiServer = userPreferences[UserPreferences.enableMultiServerLibraries]
		shuffleContentType = userPreferences[UserPreferences.shuffleContentType]
		clockBehavior = userPreferences[UserPreferences.clockBehavior]
	}

	// Load user views/libraries
	val userViewsRepository = koinInject<UserViewsRepository>()
	var userViews by remember { mutableStateOf<List<BaseItemDto>>(emptyList()) }

	LaunchedEffect(Unit) {
		userViewsRepository.views.collect { views ->
			userViews = views.toList()
		}
	}

	// Load aggregated libraries
	val multiServerRepository = koinInject<MultiServerRepository>()
	var aggregatedLibraries by remember { mutableStateOf<List<AggregatedLibrary>>(emptyList()) }

	LaunchedEffect(Unit) {
		if (enableMultiServer) {
			withContext(Dispatchers.IO) {
				aggregatedLibraries = multiServerRepository.getAggregatedLibraries()
			}
		}
	}

	// Track if sidebar is expanded (has focus)
	var isExpanded by remember { mutableStateOf(false) }

	CollapsibleSidebarContent(
		isExpanded = isExpanded,
		onExpandedChange = { isExpanded = it },
		activeButton = activeButton,
		activeLibraryId = activeLibraryId,
		userImageUrl = userImageUrl,
		userName = currentUser?.name ?: "User",
		activity = activity,
		sessionRepository = sessionRepository,
		mediaManager = mediaManager,
		userViews = userViews,
		aggregatedLibraries = aggregatedLibraries,
		enableMultiServer = enableMultiServer,
		shuffleContentType = shuffleContentType,
		toolbarButtons = toolbarButtons,
		clockBehavior = clockBehavior,
	)
}

@Composable
private fun CollapsibleSidebarContent(
	isExpanded: Boolean,
	onExpandedChange: (Boolean) -> Unit,
	activeButton: NavbarActiveButton,
	activeLibraryId: UUID?,
	userImageUrl: String?,
	userName: String,
	activity: android.app.Activity?,
	sessionRepository: SessionRepository,
	mediaManager: MediaManager,
	userViews: List<BaseItemDto> = emptyList(),
	aggregatedLibraries: List<AggregatedLibrary> = emptyList(),
	enableMultiServer: Boolean = false,
	shuffleContentType: String = "both",
	toolbarButtons: List<ToolbarButton> = emptyList(),
	clockBehavior: ClockBehavior = ClockBehavior.ALWAYS,
) {
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	val navigationRepository = koinInject<NavigationRepository>()
	val itemLauncher = koinInject<ItemLauncher>()
	val settingsViewModel = koinActivityViewModel<SettingsViewModel>()
	val syncPlayViewModel = koinActivityViewModel<SyncPlayViewModel>()
	val apiClient = koinInject<ApiClient>()
	val shuffleManager = koinInject<ShuffleManager>()
	val themeMusicPlayer = koinInject<ThemeMusicPlayer>()

	var showShuffleDialog by remember { mutableStateOf(false) }
	val isShuffling by shuffleManager.isShuffling.collectAsState()

	// No local fallback — Tentacle backend always provides toolbar config
	val configuredIds = toolbarButtons.filter { it.enabled }.map { it.id }

	val homeIcon = ImageVector.vectorResource(R.drawable.ic_house)
	val searchIcon = ImageVector.vectorResource(R.drawable.ic_search)
	val shuffleIcon = ImageVector.vectorResource(R.drawable.ic_shuffle)
	val genresIcon = ImageVector.vectorResource(R.drawable.ic_masks)
	val favoritesIcon = ImageVector.vectorResource(R.drawable.ic_heart)
	val librariesIcon = ImageVector.vectorResource(R.drawable.ic_clapperboard)
	val settingsIcon = ImageVector.vectorResource(R.drawable.ic_settings)

	val sidebarWidth by animateDpAsState(
		targetValue = if (isExpanded) 280.dp else 56.dp,
		label = "sidebarWidth"
	)

	val expandedBackground = Brush.horizontalGradient(
		colors = listOf(
			Color.Black.copy(alpha = 0.9f),
			Color.Black.copy(alpha = 0.7f),
			Color.Transparent
		)
	)

	val scrollState = rememberScrollState()

	val homeFocusRequester = remember { FocusRequester() }

	var librariesHasFocus by remember { mutableStateOf(false) }
	var librariesExpanded by remember { mutableStateOf(false) }

	LaunchedEffect(isExpanded) {
		if (isExpanded) {
			themeMusicPlayer.stop()
			scrollState.animateScrollTo(0)
			homeFocusRequester.requestFocus()
		}
	}

	// Get root view to check for rowsFragment (HomeFragment)
	val rootView = LocalView.current.rootView
	// Home's own sidebar: Home stays (hidden) in the view tree under the screens opened from it
	// (DestinationFragmentView), so finding its rows there no longer means Home is on screen.
	val isHomeFragment = activeButton == NavbarActiveButton.Home
	val isSearchFragment = activeButton == NavbarActiveButton.Search

	// Show clock in top right based on clockBehavior preference
	val showClock = clockBehavior == ClockBehavior.ALWAYS || clockBehavior == ClockBehavior.IN_MENUS

	// Parent Box to contain both sidebar and clock
	Box(
		modifier = Modifier
			.fillMaxHeight()
			.fillMaxWidth()
	) {
		// Sidebar Box
		Box(
			modifier = Modifier
			.fillMaxHeight()
			.width(sidebarWidth)
			.clipToBounds()
			.then(
				if (isExpanded) {
					Modifier.background(expandedBackground)
				} else {
					Modifier
				}
			)
			.then(
				// Add key handler for HomeFragment (media bar case) and SearchFragment
				if (isHomeFragment || isSearchFragment) {
					Modifier.onKeyEvent { keyEvent ->
						if (keyEvent.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN &&
							keyEvent.key == Key.DirectionRight) {
							when {
								isHomeFragment -> {
									// Navigate back to rowsFragment
									val rowsFragment = rootView.findViewById<android.view.View?>(R.id.rowsFragment)
									if (rowsFragment != null) {
										rowsFragment.requestFocus()
										true
									} else {
										false
									}
								}
								isSearchFragment -> {
									// For SearchFragment, find any VerticalGridView (search results) or focusable view
									val contentView = rootView.findViewById<android.view.ViewGroup?>(android.R.id.content)
									var focusTarget: android.view.View? = null

									// Try to find a VerticalGridView (search results)
									contentView?.let { parent ->
										fun findVerticalGridView(view: android.view.View): android.view.View? {
											if (view is androidx.leanback.widget.VerticalGridView) return view
											if (view is android.view.ViewGroup) {
												for (i in 0 until view.childCount) {
													val result = findVerticalGridView(view.getChildAt(i))
													if (result != null) return result
												}
											}
											return null
										}
										focusTarget = findVerticalGridView(parent)
									}

									// If no VerticalGridView found, try any focusable view to the right
									if (focusTarget == null) {
										focusTarget = contentView?.focusSearch(android.view.View.FOCUS_RIGHT)
									}

									if (focusTarget != null) {
										focusTarget.requestFocus()
										true
									} else {
										false
									}
								}
								else -> false
							}
						} else {
							false
						}
					}
				} else {
					// Generic handler for other fragments - allow DPAD_RIGHT to exit sidebar
					Modifier.onKeyEvent { keyEvent ->
						if (keyEvent.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN &&
							keyEvent.key == Key.DirectionRight) {
							// Find the currently focused view and search for the next focusable to the right
							val focused = rootView.findFocus()
							val focusTarget = focused?.focusSearch(android.view.View.FOCUS_RIGHT)
							if (focusTarget != null && focusTarget != focused) {
								focusTarget.requestFocus()
								true
							} else {
								// Fallback: collapse sidebar by clearing focus
								onExpandedChange(false)
								false
							}
						} else {
							false
						}
					}
				}
			)
			.onFocusChanged { focusState ->
				onExpandedChange(focusState.hasFocus)
			}
	) {
		Column(
			modifier = Modifier
				.fillMaxHeight()
				.padding(vertical = 16.dp, horizontal = 8.dp),
		) {
			Column {
				SidebarIconItem(
					icon = null,
					imageUrl = userImageUrl,
					label = userName,
					showLabel = isExpanded,
					isExpanded = isExpanded,
					onClick = {
						if (activeButton != NavbarActiveButton.User) {
							mediaManager.clearAudioQueue()
							sessionRepository.destroyCurrentSession()
							activity?.startActivity(ActivityDestinations.startup(activity))
							activity?.finishAfterTransition()
						}
					}
				)
			}

			Column(
				modifier = Modifier
					.weight(1f)
					.verticalScroll(scrollState),
				horizontalAlignment = Alignment.Start,
				verticalArrangement = if (isExpanded) Arrangement.Top else Arrangement.Center
			) {
				// Home is always first
				SidebarIconItem(
					icon = homeIcon,
					label = stringResource(R.string.lbl_home),
					showLabel = isExpanded,
					isExpanded = isExpanded,
					focusRequester = homeFocusRequester,
					onClick = {
						navigationRepository.goHome()
					}
				)

				Spacer(modifier = Modifier.height(2.dp))

				// Render buttons in Tentacle dashboard config order (same pattern as Navbar.kt)
				for (btnId in configuredIds) {
					when (btnId) {
						"search" -> {
							SidebarIconItem(
								icon = searchIcon,
								label = stringResource(R.string.lbl_search),
								showLabel = isExpanded,
								isExpanded = isExpanded,
								onClick = {
									navigationRepository.navigate(Destinations.search())
								}
							)
							Spacer(modifier = Modifier.height(2.dp))
						}
						"discover" -> {
							SidebarIconItem(
								icon = ImageVector.vectorResource(R.drawable.ic_compass),
								label = stringResource(R.string.lbl_add_media),
								showLabel = isExpanded,
								isExpanded = isExpanded,
								onClick = {
									navigationRepository.navigate(Destinations.tentacleDiscover)
								}
							)
							Spacer(modifier = Modifier.height(2.dp))
						}
						"activity" -> {
							SidebarIconItem(
								icon = ImageVector.vectorResource(R.drawable.ic_info_circle),
								label = stringResource(R.string.lbl_downloads),
								showLabel = isExpanded,
								isExpanded = isExpanded,
								onClick = {
									navigationRepository.navigate(Destinations.tentacleActivity)
								}
							)
							Spacer(modifier = Modifier.height(2.dp))
						}
						"favorites" -> {
							SidebarIconItem(
								icon = favoritesIcon,
								label = stringResource(R.string.lbl_favorites),
								showLabel = isExpanded,
								isExpanded = isExpanded,
								onClick = {
									navigationRepository.navigate(Destinations.allFavorites)
								}
							)
							Spacer(modifier = Modifier.height(2.dp))
						}
						"shuffle" -> {
							if (shuffleContentType != "disabled") {
								SidebarIconItem(
									icon = shuffleIcon,
									label = if (isShuffling) "..." else stringResource(R.string.lbl_shuffle),
									showLabel = isExpanded,
									isExpanded = isExpanded,
									onClick = {
										if (!isShuffling) {
											kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
												shuffleManager.quickShuffle(context)
											}
										}
									},
									onLongClick = { showShuffleDialog = true }
								)
								Spacer(modifier = Modifier.height(2.dp))
							}
						}
						"genres" -> {
							SidebarIconItem(
								icon = genresIcon,
								label = stringResource(R.string.lbl_genres),
								showLabel = isExpanded,
								isExpanded = isExpanded,
								onClick = {
									navigationRepository.navigate(Destinations.allGenres)
								}
							)
							Spacer(modifier = Modifier.height(2.dp))
						}
						"libraries" -> {
							val librariesFocusRequester = remember { FocusRequester() }
							Column(
								modifier = Modifier.onFocusChanged { focusState ->
									librariesHasFocus = focusState.hasFocus
								}
							) {
								LaunchedEffect(librariesHasFocus) {
									if (!librariesHasFocus && librariesExpanded) {
										delay(100)
										librariesExpanded = false
									}
								}

								LaunchedEffect(isExpanded) {
									if (!isExpanded) librariesExpanded = false
								}

								SidebarIconItem(
									icon = librariesIcon,
									label = stringResource(R.string.pref_libraries),
									showLabel = isExpanded,
									isExpanded = isExpanded,
									onClick = {
										librariesExpanded = !librariesExpanded
										if (librariesExpanded) {
											scope.launch {
												librariesFocusRequester.requestFocus()
											}
										}
									}
								)

								if (isExpanded && librariesExpanded) {
									if (enableMultiServer && aggregatedLibraries.isNotEmpty()) {
										aggregatedLibraries.forEachIndexed { index, aggLib ->
											SidebarTextItem(
												label = aggLib.displayName,
												modifier = if (index == 0) Modifier.focusRequester(librariesFocusRequester) else Modifier,
												onClick = {
													scope.launch {
														val destination = if (itemLauncher.isRecordingFolder(aggLib.library.id)) Destinations.liveTvRecordings else when (aggLib.library.collectionType) {
															CollectionType.LIVETV, CollectionType.MUSIC -> {
																itemLauncher.getUserViewDestination(aggLib.library)
															}
															else -> {
																Destinations.libraryBrowser(aggLib.library, aggLib.server.id, aggLib.userId)
															}
														}
														navigationRepository.navigate(destination)
													}
												}
											)
										}
									} else {
										userViews.forEachIndexed { index, library ->
											SidebarTextItem(
												label = library.name ?: "",
												modifier = if (index == 0) Modifier.focusRequester(librariesFocusRequester) else Modifier,
												onClick = {
													val destination = itemLauncher.getUserViewDestination(library)
													navigationRepository.navigate(destination)
												}
											)
										}
									}
								}
							}
							Spacer(modifier = Modifier.height(2.dp))
						}
					}
				}
			}

			Column {
				SidebarIconItem(
					icon = settingsIcon,
					label = stringResource(R.string.settings),
					showLabel = isExpanded,
					isExpanded = isExpanded,
					onClick = {
						scope.launch {
							settingsViewModel.show()
						}
					}
				)
			}
		}
	}

		// Clock display in top right corner of screen
		if (showClock) {
			Box(
				modifier = Modifier
					.fillMaxWidth()
					.padding(top = 24.dp, end = 32.dp)
					.align(Alignment.TopEnd)
			) {
				Box(
					modifier = Modifier.fillMaxWidth(),
					contentAlignment = Alignment.TopEnd
				) {
					ToolbarClock()
				}
			}
		}
	} // End of parent Box

	if (showShuffleDialog) {
		ShuffleOptionsDialog(
			userViews = userViews,
			aggregatedLibraries = aggregatedLibraries,
			enableMultiServer = enableMultiServer,
			shuffleContentType = shuffleContentType,
			api = apiClient,
			onDismiss = { showShuffleDialog = false },
			onShuffle = { libraryId, serverId, genreName, contentType, libraryCollectionType ->
				showShuffleDialog = false
				kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
					shuffleManager.shuffle(
						context = context,
						libraryId = libraryId,
						serverId = serverId,
						genreName = genreName,
						contentType = contentType,
						libraryCollectionType = libraryCollectionType
					)
				}
			}
		)
	}

	// SyncPlay dialog - hosted here instead of a separate activity-level ComposeView overlay
	val syncPlayVisible by syncPlayViewModel.visible.collectAsState()
	if (syncPlayVisible) {
		SyncPlayDialog(
			visible = true,
			onDismissRequest = { syncPlayViewModel.hide() }
		)
	}
}

@Composable
private fun SidebarIconItem(
	icon: ImageVector?,
	imageUrl: String? = null,
	label: String,
	showLabel: Boolean,
	isExpanded: Boolean,
	focusRequester: FocusRequester? = null,
	onFocusChanged: ((Boolean) -> Unit)? = null,
	onClick: () -> Unit,
	onLongClick: (() -> Unit)? = null
) {
	val interactionSource = remember { MutableInteractionSource() }
	val isFocused by interactionSource.collectIsFocusedAsState()
	val scope = rememberCoroutineScope()
	var longPressJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
	var longPressTriggered by remember { mutableStateOf(false) }

	LaunchedEffect(isFocused) {
		onFocusChanged?.invoke(isFocused)
	}

	val focusedColor = focusBorderColor()
	val iconAlpha by animateFloatAsState(
		targetValue = if (isExpanded || imageUrl != null) 1f else 0.5f,
		label = "iconAlpha"
	)
	val iconColor = Color.White.copy(alpha = iconAlpha)
	val textColor = Color.White

	// Delay label appearance until sidebar width animation has partially completed
	var delayedShowLabel by remember { mutableStateOf(showLabel) }
	LaunchedEffect(showLabel) {
		if (showLabel) {
			delay(150)
			delayedShowLabel = true
		} else {
			// Instantly hide labels before width starts shrinking
			delayedShowLabel = false
		}
	}

	Row(
		modifier = Modifier
			.then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
			.then(
				if (isFocused) {
					Modifier
						.border(2.dp, focusedColor, RoundedCornerShape(24.dp))
						.padding(horizontal = 4.dp)
				} else {
					Modifier.padding(horizontal = 4.dp)
				}
			)
			.focusable(interactionSource = interactionSource)
			.onKeyEvent { keyEvent ->
				if (keyEvent.key == Key.DirectionCenter || keyEvent.key == Key.Enter) {
					when (keyEvent.nativeKeyEvent.action) {
						android.view.KeyEvent.ACTION_DOWN -> {
							if (longPressJob == null && onLongClick != null) {
								longPressTriggered = false
								longPressJob = scope.launch {
									delay(500L)
									longPressTriggered = true
									onLongClick()
								}
							}
							true
						}
						android.view.KeyEvent.ACTION_UP -> {
							longPressJob?.cancel()
							longPressJob = null
							if (!longPressTriggered) {
								onClick()
							}
							longPressTriggered = false
							true
						}
						else -> false
					}
				} else {
					false
				}
			}
			.combinedClickable(
				interactionSource = interactionSource,
				indication = null,
				onClick = onClick,
				onLongClick = onLongClick
			)
			.padding(vertical = 6.dp, horizontal = 4.dp),
		verticalAlignment = Alignment.CenterVertically
	) {
		Box(
			modifier = Modifier.size(32.dp),
			contentAlignment = Alignment.Center
		) {
			if (imageUrl != null) {
				AsyncImage(
					model = imageUrl,
					contentDescription = label,
					modifier = Modifier
						.size(32.dp)
						.clip(CircleShape),
					contentScale = ContentScale.Crop
				)
			} else if (icon != null) {
				Icon(
					imageVector = icon,
					contentDescription = label,
					modifier = Modifier.size(24.dp),
					tint = iconColor
				)
			}
		}

		if (delayedShowLabel) {
			Row {
				Spacer(modifier = Modifier.width(12.dp))
				Text(
					text = label,
					color = textColor,
					fontSize = 16.sp
				)
				Spacer(modifier = Modifier.width(8.dp))
			}
		}
	}
}

@Composable
private fun SidebarTextItem(
	label: String,
	modifier: Modifier = Modifier,
	onClick: () -> Unit
) {
	val interactionSource = remember { MutableInteractionSource() }
	val isFocused by interactionSource.collectIsFocusedAsState()

	val focusedColor = focusBorderColor()
	val textColor = Color.White

	Row(
		modifier = modifier
			.focusable(interactionSource = interactionSource)
			.onKeyEvent { keyEvent ->
				if (keyEvent.key == Key.DirectionCenter || keyEvent.key == Key.Enter) {
					when (keyEvent.nativeKeyEvent.action) {
						android.view.KeyEvent.ACTION_UP -> {
							onClick()
							true
						}
						android.view.KeyEvent.ACTION_DOWN -> true
						else -> false
					}
				} else {
					false
				}
			}
			.then(
				if (isFocused) {
					Modifier
						.border(2.dp, focusedColor, RoundedCornerShape(24.dp))
						.padding(horizontal = 4.dp)
				} else {
					Modifier.padding(horizontal = 4.dp)
				}
			)
			.clickable(
				interactionSource = interactionSource,
				indication = null,
				onClick = onClick
			)
			.padding(vertical = 6.dp, horizontal = 4.dp),
		verticalAlignment = Alignment.CenterVertically
	) {
		Spacer(modifier = Modifier.width(48.dp))
		Text(
			text = label,
			color = textColor,
			fontSize = 16.sp
		)
		Spacer(modifier = Modifier.width(8.dp))
	}
}
