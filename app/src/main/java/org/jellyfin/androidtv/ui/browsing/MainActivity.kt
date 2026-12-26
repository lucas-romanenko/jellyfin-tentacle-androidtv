package org.jellyfin.androidtv.ui.browsing

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentFactory
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.SessionRepositoryState
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.data.repository.TentacleRepository
import org.jellyfin.androidtv.data.syncplay.SyncPlayManager
import org.jellyfin.androidtv.databinding.ActivityMainBinding
import org.jellyfin.androidtv.integration.LeanbackChannelWorker
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.ui.InteractionTrackerViewModel
import org.jellyfin.androidtv.ui.background.AppBackground
import org.jellyfin.androidtv.ui.home.HomeTiming
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationAction
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.notification.NOTIFICATION_POLL_MS
import org.jellyfin.androidtv.ui.notification.NotificationToastHost
import org.jellyfin.androidtv.ui.notification.NotificationToastQueue
import org.jellyfin.androidtv.ui.notification.nextNotificationPoll
import org.jellyfin.androidtv.ui.notification.toastCanShow
import org.jellyfin.androidtv.ui.playback.PlaybackLauncher
import org.jellyfin.androidtv.ui.playback.ThemeMusicPlayer
import org.jellyfin.androidtv.ui.screensaver.InAppScreensaver
import org.jellyfin.androidtv.ui.settings.compat.MainActivitySettings
import org.jellyfin.androidtv.ui.startup.SavedScreens
import org.jellyfin.androidtv.ui.startup.StartupActivity
import org.jellyfin.androidtv.ui.startup.keepsSavedScreens
import org.jellyfin.androidtv.ui.update.UpdatePrompt
import org.jellyfin.androidtv.util.UUIDUtils
import org.jellyfin.androidtv.util.applyTheme
import org.jellyfin.androidtv.util.isMediaSessionKeyEvent
import org.jellyfin.playback.core.PlaybackManager
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class MainActivity : FragmentActivity() {
	private val navigationRepository by inject<NavigationRepository>()
	private val sessionRepository by inject<SessionRepository>()
	private val userRepository by inject<UserRepository>()
	private val interactionTrackerViewModel by viewModel<InteractionTrackerViewModel>()
	private val workManager by inject<WorkManager>()
	private val userPreferences by inject<UserPreferences>()
	private val themeMusicPlayer by inject<ThemeMusicPlayer>()
	private val syncPlayManager by inject<SyncPlayManager>()
	private val playbackLauncher by inject<PlaybackLauncher>()
	private val playbackManager by inject<PlaybackManager>()
	private val tentacleRepository by inject<TentacleRepository>()

	/** The screen in front (the last content fragment resumed): no toasts on a player. */
	private val frontScreen = MutableStateFlow<Class<out Fragment>?>(null)

	private lateinit var binding: ActivityMainBinding
	private val showExitDialog = mutableStateOf(false)

	private val backPressedCallback = object : OnBackPressedCallback(false) {
		override fun handleOnBackPressed() {
			if (navigationRepository.canGoBack) {
				navigationRepository.goBack()
			} else {
				// User is on home screen — focus navbar first, exit on second press
				val navbarView = findViewById<View>(R.id.toolbar)?.takeIf { it.isShown }
					?: findViewById<View>(R.id.sidebar)?.takeIf { it.isShown }

				if (navbarView != null && navbarView.findFocus() !== currentFocus) {
					navbarView.requestFocus()
				} else {
					showExitConfirmation()
				}
			}
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		HomeTiming.mark("MainActivity onCreate")
		applyTheme()

		// The process ended in the background with a player in front: what it played is gone, and
		// made again it said there is nothing to play and went to Home. An empty fragment takes
		// its place until the view goes back to the screen it was opened from.
		val processEnded = savedInstanceState != null && !navigationRepository.canGoBack
		if (processEnded) supportFragmentManager.fragmentFactory = NoPlayersFragmentFactory()
		super.onCreate(savedInstanceState)
		if (processEnded) supportFragmentManager.fragmentFactory = FragmentFactory()

		// Inflate layout immediately so the window has content during activity
		// transition — prevents black flash while waiting for session validation.
		binding = ActivityMainBinding.inflate(layoutInflater)
		// No theme fallback: the window background below provides the same solid color,
		// so skipping the fallback saves a fullscreen GPU pass per frame.
		binding.background.setContent { AppBackground(showThemeFallback = false) }
		setContentView(binding.root)
		binding.contentView.processEnded = processEnded

		// StartupActivity left the screens Android gave back to come back (the launcher icon after
		// the process ended, #278): only this person's, never another's. Otherwise Home.
		val resumeFor = SavedScreens.take()
		if (resumeFor != null && !keepsSavedScreens(resumeFor, processEnded, savedInstanceState?.getString(SavedScreens.KEY_OWNER))) {
			Timber.i("Saved screens aren't this person's: Home")
			navigationRepository.reset(null, true)
		}

		// Replace the splash-image windowBackground (inherited from the theme for cold
		// start) with a flat color. The window background is redrawn under everything on
		// every frame — sampling the splash bitmap there was a permanent fullscreen GPU
		// pass that the MediaTek-class GPUs in TVs cannot spare. Deferred past the first
		// draw so the StartupActivity splash hands off seamlessly instead of flashing a
		// dark frame between the splash and the home loading overlay.
		window.decorView.post {
			window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(androidx.core.content.ContextCompat.getColor(this, R.color.not_quite_black)))
		}

		// Wait for session restoration before validating authentication
		// This prevents race condition where activity recreates before session is restored
		lifecycleScope.launch {
			sessionRepository.state
				.filter { it == SessionRepositoryState.READY }
				.first()

			if (!validateAuthentication()) return@launch

			HomeTiming.mark("MainActivity: session ready")
			setupSyncPlayQueueLauncher()
			setupActivity(savedInstanceState)
			HomeTiming.mark("MainActivity: set up")
		}
	}

	private fun setupActivity(savedInstanceState: Bundle?) {
		interactionTrackerViewModel.keepScreenOn.flowWithLifecycle(lifecycle, Lifecycle.State.RESUMED)
			.onEach { keepScreenOn ->
				if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
				else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
			}.launchIn(lifecycleScope)

		onBackPressedDispatcher.addCallback(this, backPressedCallback)
		if (savedInstanceState == null && navigationRepository.canGoBack) navigationRepository.reset(clearHistory = true)

		navigationRepository.currentAction
			.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
			.onEach { action ->
				// A finishing activity (switching user) leaves the action to the next one.
				if (isFinishing) return@onEach
				handleNavigationAction(action)
				// Done: the next start (the TV waking, the app back in front) doesn't run it again.
				navigationRepository.onActionHandled(action)
				// Always enable back callback to handle exit confirmation
				backPressedCallback.isEnabled = true
				interactionTrackerViewModel.notifyInteraction(canCancel = false, userInitiated = false)
			}.launchIn(lifecycleScope)

		// Layout already inflated + setContentView called in onCreate.
		// Replace the splash drawable window background with a plain color now that
		// the layout is rendered — prevents the logo from peeking through on other screens.
		window.setBackgroundDrawableResource(R.color.not_quite_black)

		// Wire up the remaining Compose views.
		binding.settings.setContent { MainActivitySettings() }
		binding.screensaver.setContent { InAppScreensaver() }
		binding.exitDialog.setContent {
			if (showExitDialog.value) {
				ExitConfirmationDialog(
					onConfirm = { finish() },
					onDismiss = { showExitDialog.value = false },
				)
			}
		}

		setupNotificationToasts()

		// The new-version notification was selected (Home runs the automatic check)
		UpdatePrompt.openIfRequested(this)
	}

	/**
	 * Tentacle's notifications (requests, ready to watch, problems) as toasts on every screen
	 * but the players. Pushed through the socket (SocketHandler) and polled here as a fallback.
	 */
	private fun setupNotificationToasts() {
		supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
			override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
				if (f.id == R.id.container) frontScreen.value = f::class.java
			}
		}, false)

		val canShow = combine(lifecycle.currentStateFlow, frontScreen, interactionTrackerViewModel.visible) { state, screen, screensaver ->
			toastCanShow(state.isAtLeast(Lifecycle.State.RESUMED), screen, screensaver)
		}.stateIn(lifecycleScope, SharingStarted.Eagerly, false)

		val toasts = NotificationToastQueue(
			scope = lifecycleScope,
			pending = tentacleRepository.pendingNotifications,
			canShow = canShow,
			onSeen = {
				tentacleRepository.dismissNotification(it.id)
				tentacleRepository.consumeNotification(it.id)
			},
		)
		toasts.start()

		binding.notificationToast.setContent {
			NotificationToastHost(toasts) { notification ->
				// Tentacle sends Jellyfin's dashless 32-hex id, which java.util.UUID.fromString rejects.
				notification.jellyfinItemId?.takeIf { it.isNotEmpty() }?.let(UUIDUtils::parseUUID)?.let { itemId ->
					navigationRepository.navigate(Destinations.itemDetails(itemId))
				}
			}
		}

		// The poll, while a toast could show: at once when it can again (back from a player or
		// another app), then every 15 s; while the server is not answering, 15 s doubling to
		// 2 min, back to 15 s with the first answer (#49).
		lifecycleScope.launch {
			canShow.collectLatest { ok ->
				if (!ok) return@collectLatest
				var wait = NOTIFICATION_POLL_MS
				while (true) {
					val answered = try {
						tentacleRepository.pollNotifications() != null
					} catch (_: Exception) {
						false
					}
					wait = nextNotificationPoll(wait, answered)
					delay(wait)
				}
			}
		}
	}
	
	private fun setupSyncPlayQueueLauncher() {
		// Set up callback to handle queue loading when no active PlaybackController exists
		syncPlayManager.queueLaunchCallback = { itemIds, startIndex, startPositionTicks ->
			lifecycleScope.launch {
				val queueResult = org.jellyfin.androidtv.data.syncplay.SyncPlayQueueHelper.fetchQueue(
					itemIds = itemIds,
					startIndex = startIndex,
					startPositionTicks = startPositionTicks,
				)
				
				if (queueResult != null) {
					playbackLauncher.launch(
						context = this@MainActivity,
						items = queueResult.items,
						position = queueResult.startPositionMs.toInt(),
						itemsPosition = queueResult.startIndex
					)
				}
			}
		}
	}

	override fun onResume() {
		super.onResume()

		// Skip auth check while session is still restoring — onCreate handles it once READY.
		// Prevents false bounce to StartupActivity when returning from external player after process death.
		if (sessionRepository.state.value != SessionRepositoryState.READY) return

		if (!validateAuthentication()) return

		applyTheme()

		interactionTrackerViewModel.activityPaused = false

		UpdatePrompt.openIfRequested(this)
	}

	private fun validateAuthentication(): Boolean {
		if (sessionRepository.currentSession.value == null || userRepository.currentUser.value == null) {
			Timber.w("Activity ${this::class.qualifiedName} started without a session, bouncing to StartupActivity")
			startActivity(Intent(this, StartupActivity::class.java))
			finish()
			return false
		}

		return true
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		// Whose screens these are, for the launcher icon after the process ended (#278)
		SavedScreens.owner(sessionRepository.currentSession.value)?.let { outState.putString(SavedScreens.KEY_OWNER, it) }
	}

	override fun onRestoreInstanceState(savedInstanceState: Bundle) {
		super.onRestoreInstanceState(savedInstanceState)

		// The process ended in the background: the screens came back with the view, Back's history didn't
		navigationRepository.restore(binding.contentView.screens)
		// Nothing navigates after this, so no action turns Back's handling on (setupActivity)
		if (binding.contentView.screens.isNotEmpty()) backPressedCallback.isEnabled = true
	}

	override fun onPause() {
		super.onPause()

		interactionTrackerViewModel.activityPaused = true
	}

	override fun onStop() {
		super.onStop()

		// Stop theme music when app goes to background
		themeMusicPlayer.stop()

		workManager.enqueue(OneTimeWorkRequestBuilder<LeanbackChannelWorker>().build())

		// Only destroy session if app is finishing, not just temporarily stopping
		if (isFinishing) {
			// Stop playback, which frees the decoders and clears the queue. Do NOT release():
			// PlaybackManager is a process-wide singleton and release() empties its service list
			// for good, but finishing this Activity does not end the process — "Switch account"
			// finishes it and opens the next MainActivity in the same process, which then got a
			// manager with no QueueService and crashed on the first `queue` access (the navbar's
			// Now Playing button, the video player).
			playbackManager.state.stop()
			lifecycleScope.launch(Dispatchers.IO) {
				Timber.i("MainActivity finishing - destroying session")
				sessionRepository.restoreSession(destroyOnly = true)
			}
		} else {
			Timber.d("MainActivity stopped (not finishing) - preserving session")
		}
	}

	private fun handleNavigationAction(action: NavigationAction) {

		when (action) {
			is NavigationAction.NavigateFragment -> binding.contentView.navigate(action)
			NavigationAction.GoBack -> binding.contentView.goBack()
			NavigationAction.PopToFirst -> binding.contentView.popToFirst()

			NavigationAction.Nothing -> Unit
		}
	}

	// Forward key events to fragments
	private fun Fragment.onKeyEvent(keyCode: Int, event: KeyEvent?): Boolean {
		// Home stays hidden under the screen opened from it (DestinationFragmentView): not its keys.
		if (isHidden) return false
		var result = childFragmentManager.fragments.any { it.onKeyEvent(keyCode, event) }
		if (!result && this is View.OnKeyListener) result = onKey(currentFocus, keyCode, event)
		return result
	}

	private fun onKeyEvent(keyCode: Int, event: KeyEvent?): Boolean {
		// Ignore the key event that closes the screensaver
		if (interactionTrackerViewModel.visible.value) {
			interactionTrackerViewModel.notifyInteraction(canCancel = event?.action == KeyEvent.ACTION_UP, userInitiated = true)
			return true
		}

		return supportFragmentManager.fragments
			.any { it.onKeyEvent(keyCode, event) }
	}

	override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
		onKeyEvent(keyCode, event) || super.onKeyDown(keyCode, event)

	override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean =
		onKeyEvent(keyCode, event) || super.onKeyUp(keyCode, event)

	override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean =
		onKeyEvent(keyCode, event) || super.onKeyUp(keyCode, event)

	override fun onUserInteraction() {
		super.onUserInteraction()

		interactionTrackerViewModel.notifyInteraction(false, userInitiated = true)
	}

	@Suppress("RestrictedApi") // False positive
	override fun dispatchKeyEvent(event: KeyEvent): Boolean {
		// Card previews wait for the D-pad to rest (H6).
		org.jellyfin.androidtv.ui.composable.item.KeyActivity.note()

		// Ignore the key event that closes the screensaver
		if (!event.isMediaSessionKeyEvent() && interactionTrackerViewModel.visible.value) {
			interactionTrackerViewModel.notifyInteraction(canCancel = event.action == KeyEvent.ACTION_UP, userInitiated = true)
			return true
		}

		@Suppress("RestrictedApi") // False positive
		return super.dispatchKeyEvent(event)
	}

	@Suppress("RestrictedApi") // False positive
	override fun dispatchKeyShortcutEvent(event: KeyEvent): Boolean {
		// Ignore the key event that closes the screensaver
		if (!event.isMediaSessionKeyEvent() && interactionTrackerViewModel.visible.value) {
			interactionTrackerViewModel.notifyInteraction(canCancel = event.action == KeyEvent.ACTION_UP, userInitiated = true)
			return true
		}

		@Suppress("RestrictedApi") // False positive
		return super.dispatchKeyShortcutEvent(event)
	}

	override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
		// Ignore the touch event that closes the screensaver
		if (interactionTrackerViewModel.visible.value) {
			interactionTrackerViewModel.notifyInteraction(canCancel = true, userInitiated = true)
			return true
		}

		return super.dispatchTouchEvent(ev)
	}

	private fun showExitConfirmation() {
		if (!userPreferences[UserPreferences.confirmExit]) {
			finish()
			return
		}

		showExitDialog.value = true
	}

	override fun onDestroy() {
		showExitDialog.value = false
		super.onDestroy()
	}

	override fun onConfigurationChanged(newConfig: Configuration) {
		super.onConfigurationChanged(newConfig)

		// Check if this is just an input device change (keyboard/navigation)
		// These changes don't require theme reapplication and can cause visual glitches during playback
		val isInputDeviceChange = newConfig.keyboard != resources.configuration.keyboard ||
			newConfig.keyboardHidden != resources.configuration.keyboardHidden ||
			newConfig.navigation != resources.configuration.navigation

		if (isInputDeviceChange) {
			Timber.d("Input device configuration changed - preserving activity and playback state without theme reapplication")
			// Don't call applyTheme() for input device changes to avoid visual glitches during playback
		} else {
			Timber.d("Configuration changed - applying theme")
			applyTheme()
		}
	}
}
