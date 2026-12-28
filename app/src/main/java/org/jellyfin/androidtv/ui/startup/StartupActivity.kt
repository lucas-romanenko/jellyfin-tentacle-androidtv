package org.jellyfin.androidtv.ui.startup

import android.Manifest
import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.commit
import androidx.fragment.app.replace
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.JellyfinApplication
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.SessionRepositoryState
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.auth.repository.retryUnanswered
import org.jellyfin.androidtv.data.repository.UserViewsRepository
import org.jellyfin.androidtv.databinding.ActivityStartupBinding
import org.jellyfin.androidtv.ui.background.AppBackground
import org.jellyfin.androidtv.ui.home.HomeTiming
import org.jellyfin.androidtv.ui.home.mediabar.MediaBarSlideshowViewModel
import org.jellyfin.androidtv.ui.background.UpdateCheckWorker
import org.jellyfin.androidtv.ui.browsing.MainActivity
import org.jellyfin.androidtv.ui.itemhandling.ItemLauncher
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.MediaManager
import org.jellyfin.androidtv.ui.startup.fragment.SelectServerFragment
import org.jellyfin.androidtv.ui.startup.fragment.ServerFragment
import org.jellyfin.androidtv.ui.startup.fragment.SplashFragment
import org.jellyfin.androidtv.ui.startup.fragment.StartupToolbarFragment
import org.jellyfin.androidtv.ui.update.UpdatePrompt
import org.jellyfin.androidtv.util.applyTheme
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber
import java.util.UUID

class StartupActivity : FragmentActivity() {
	companion object {
		const val EXTRA_ITEM_ID = "ItemId"
		const val EXTRA_ITEM_IS_USER_VIEW = "ItemIsUserView"
		const val EXTRA_HIDE_SPLASH = "HideSplash"
	}

	private val startupViewModel: StartupViewModel by viewModel()
	private val api: ApiClient by inject()
	private val mediaManager: MediaManager by inject()
	private val sessionRepository: SessionRepository by inject()
	private val userRepository: UserRepository by inject()
	private val navigationRepository: NavigationRepository by inject()
	private val itemLauncher: ItemLauncher by inject()
	private val userViewsRepository: UserViewsRepository by inject()
	private val mediaBarViewModel: MediaBarSlideshowViewModel by inject()

	private lateinit var binding: ActivityStartupBinding

	// The user selection (a pick, a PIN, a sign-in) was shown in this start: it opens Home (#278)
	private var userPicked = false

	private val networkPermissionsRequester = registerForActivityResult(
		ActivityResultContracts.RequestMultiplePermissions()
	) { grants ->
		val anyRejected = grants.any { !it.value }

		if (anyRejected) {
			// Permission denied, exit the app.
			Toast.makeText(this, R.string.no_network_permissions, Toast.LENGTH_LONG).show()
			finish()
		} else {
			onPermissionsGranted()
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		HomeTiming.mark("StartupActivity onCreate")
		applyTheme()

		super.onCreate(savedInstanceState)

		// The launcher's icon while the app runs in the background: the task is already there
		// (singleTask put this on top of MainActivity in it), so go back to it as it was instead
		// of the splash and a new Home. A cold start, a deep link, a channel card and "switch
		// user" still start here: they are the task's root or not the launcher. After the process
		// was killed the session isn't started yet, so that starts here too.
		val sessionRunning = (application as? JellyfinApplication)?.sessionStarted == true &&
			sessionRepository.currentSession.value != null
		if (resumesRunningTask(intent.action, intent.categories, isTaskRoot, sessionRunning)) {
			Timber.i("Launcher opened the running app: back to where it was")
			HomeTiming.mark("StartupActivity: resumed the running app")
			finish()
			@Suppress("DEPRECATION")
			overridePendingTransition(0, 0)
			return
		}

		binding = ActivityStartupBinding.inflate(layoutInflater)
		binding.background.setContent { AppBackground() }
		binding.screensaver.isVisible = false
		setContentView(binding.root)

		if (!intent.getBooleanExtra(EXTRA_HIDE_SPLASH, false)) showSplash()

		// The new-version notification: MainActivity opens the update dialog once it is up
		noteUpdateRequest(intent)

		// Ensure basic permissions
		networkPermissionsRequester.launch(arrayOf(Manifest.permission.INTERNET, Manifest.permission.ACCESS_NETWORK_STATE))

		// The server didn't answer (its box, the network or the VPN isn't up yet): keep trying from the
		// user selection, not while a password, a PIN or another server is being entered.
		lifecycleScope.launch {
			lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
				sessionRepository.retryUnanswered { session ->
					// Only from the user list of the server that didn't answer, not another one's
					val shown = supportFragmentManager.findFragmentById(R.id.content_view) as? ServerFragment
					hasWindowFocus() && shown?.shownServerId == session.serverId
				}
			}
		}
	}

	override fun onResume() {
		super.onResume()

		applyTheme()
	}

	private fun onPermissionsGranted() = sessionRepository.state
		.also { HomeTiming.mark("StartupActivity: permissions granted") }
		.flowWithLifecycle(lifecycle, Lifecycle.State.RESUMED)
		.filter { it == SessionRepositoryState.READY }
		.map { sessionRepository.currentSession.value }
		.distinctUntilChanged()
		.onEach { session ->
			if (session != null) {
				HomeTiming.mark("StartupActivity: session ready")
				Timber.i("Found a session in the session repository, waiting for the currentUser in the application class.")

				showSplash()

				val currentUser = userRepository.currentUser.first { it != null }
				Timber.i("CurrentUser changed to ${currentUser?.id} while waiting for startup.")

				lifecycleScope.launch {
					openNextActivity()
				}
			} else {
				// Clear audio queue in case left over from last run
				mediaManager.clearAudioQueue()

				val server = startupViewModel.getLastServer()
				if (server != null) showServer(server.id)
				else showServerSelection()
			}
		}.launchIn(lifecycleScope)

	private suspend fun openNextActivity() {
		val itemId = when {
			intent.action == Intent.ACTION_VIEW && intent.data != null -> intent.data.toString()
			else -> intent.getStringExtra(EXTRA_ITEM_ID)
		}?.toUUIDOrNull()
		val itemIsUserView = intent.getBooleanExtra(EXTRA_ITEM_IS_USER_VIEW, false)

		Timber.i("Determining next activity (action=${intent.action}, itemId=$itemId, itemIsUserView=$itemIsUserView)")

		// Start session
		HomeTiming.mark("StartupActivity: user ready")
		(application as? JellyfinApplication)?.onSessionStart()

		// Create destination
		val destination = when {
			// Search is requested
			intent.action === Intent.ACTION_SEARCH -> Destinations.search(
				query = intent.getStringExtra(SearchManager.QUERY)
			)
			// User view item is requested
			itemId != null && itemIsUserView -> runCatching {
				val item = withContext(Dispatchers.IO) {
					api.userLibraryApi.getItem(itemId = itemId).content
				}
				// Whether this is the library of Live TV's recordings: nothing has asked yet on a cold start
				if (item.collectionType == null) userViewsRepository.awaitRecordingFolders()
				itemLauncher.getUserViewDestination(item)
			}.onFailure { throwable ->
				Timber.w(throwable, "Failed to retrieve item $itemId from server.")
			}.getOrNull()
			// Other item is requested
			itemId != null -> Destinations.itemDetails(itemId)
			// No destination requested, use default
			else -> null
		}

		// The launcher icon after Android ended the process in the background: MainActivity comes
		// back with the screens it had, and keeps them when they are this person's (#278).
		val leaveScreens = leavesSavedScreens(
			action = intent.action,
			categories = intent.categories,
			isTaskRoot = isTaskRoot,
			destinationRequested = itemId != null || intent.action == Intent.ACTION_SEARCH,
			updateRequested = UpdatePrompt.openRequested,
			userPicked = userPicked,
		)
		SavedScreens.resumeFor = if (leaveScreens) SavedScreens.owner(sessionRepository.currentSession.value) else null

		if (SavedScreens.resumeFor != null) {
			Timber.i("Launcher after the process ended: the saved screens may come back")
		} else {
			// Opening Home: its hero starts loading now, while Home is created (when it was on last time).
			if (destination == null) mediaBarViewModel.startEarly()

			navigationRepository.reset(destination, true)
		}

		val intent = Intent(this, MainActivity::class.java)
		// Clear navigation history + suppress activity transition animation.
		// FLAG_ACTIVITY_NO_ANIMATION is more reliable than overridePendingTransition
		// on modern Android TV devices.
		intent.addFlags(
			Intent.FLAG_ACTIVITY_NEW_TASK
				or Intent.FLAG_ACTIVITY_TASK_ON_HOME
				or Intent.FLAG_ACTIVITY_NO_ANIMATION
		)
		Timber.i("Opening next activity $intent")
		HomeTiming.mark("StartupActivity: opening MainActivity")
		startActivity(intent)
		finish()
		// Belt-and-suspenders: also suppress via the deprecated API for older devices
		@Suppress("DEPRECATION")
		overridePendingTransition(0, 0)
	}

	// Fragment switching
	private fun showSplash() {
		// Prevent progress bar flashing
		if (supportFragmentManager.findFragmentById(R.id.content_view) is SplashFragment) return

		supportFragmentManager.commit {
			replace<SplashFragment>(R.id.content_view)
		}
	}

	private fun showServer(id: UUID) = supportFragmentManager.commit {
		userPicked = true
		replace<ServerFragment>(
			R.id.content_view, null, bundleOf(
				ServerFragment.ARG_SERVER_ID to id.toString()
			)
		)
		replace<StartupToolbarFragment>(R.id.toolbar_view)
	}

	private fun showServerSelection() = supportFragmentManager.commit {
		userPicked = true
		replace<SelectServerFragment>(R.id.content_view)
		replace<StartupToolbarFragment>(R.id.toolbar_view)
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		setIntent(intent)
		noteUpdateRequest(intent)
	}

	private fun noteUpdateRequest(intent: Intent?) {
		if (intent?.getBooleanExtra(UpdateCheckWorker.EXTRA_OPEN_UPDATES, false) == true) UpdatePrompt.openRequested = true
	}
}

/**
 * Whether the launcher's icon reopened the running app: a launcher intent (MAIN with a launcher
 * category) that put this activity on top of the task's other activities, not at its root, while
 * this process has a started session.
 */
internal fun resumesRunningTask(
	action: String?,
	categories: Set<String>?,
	isTaskRoot: Boolean,
	sessionRunning: Boolean,
): Boolean = sessionRunning &&
	!isTaskRoot &&
	action == Intent.ACTION_MAIN &&
	categories.orEmpty().any { it == Intent.CATEGORY_LAUNCHER || it == Intent.CATEGORY_LEANBACK_LAUNCHER }
