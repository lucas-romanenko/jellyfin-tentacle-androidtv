package org.jellyfin.androidtv.ui.navigation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import timber.log.Timber
import java.util.Stack

/**
 * Repository for app navigation. This manages the screens/pages for the app.
 */
interface NavigationRepository {
	/**
	 * The current action to act on.
	 *
	 * @see NavigationAction
	 */
	val currentAction: SharedFlow<NavigationAction>

	/**
	 * The activity carried out [action]: it is no longer replayed. [currentAction] keeps the last
	 * action for a collector that wasn't there yet (MainActivity, after StartupActivity's reset),
	 * but MainActivity collects only while started: without this, every restart (the TV waking,
	 * the app back in front) ran the last action again, and the start-up reset built a new Home.
	 */
	fun onActionHandled(action: NavigationAction)

	/** The last action when the activity hasn't carried it out yet ([onActionHandled]). */
	val pendingAction: NavigationAction?

	/**
	 * Android ended the app's process in the background and opened the activity again with its
	 * [screens], the first one first: this history was lost with the process, so Back closed the
	 * app. Nothing happens when there is a history, or when a screen was asked for meanwhile.
	 */
	fun restore(screens: List<Destination.Fragment>)

	/**
	 * The current fragment destination.
	 */
	val currentDestination: Destination.Fragment?

	/**
	 * Navigate to [destination].
	 *
	 * @see Destinations
	 */
	fun navigate(destination: Destination) = navigate(destination, false)

	/**
	 * Navigate to [destination].
	 *
	 * @see Destinations
	 */
	fun navigate(destination: Destination, replace: Boolean)

	/**
	 * Whether the [goBack] function will succeed or not.
	 *
	 * @see [goBack]
	 */
	val canGoBack: Boolean

	/**
	 * Go back to the previous fragment. The back stack does not consider other destination types.
	 *
	 * @see [canGoBack]
	 */
	fun goBack(): Boolean

	/**
	 * Reset navigation to the initial destination or a specific [Destination.Fragment].
	 *
	 * @param clearHistory Empty out the back stack
	 */
	fun reset(destination: Destination.Fragment? = null, clearHistory: Boolean)

	/**
	 * Reset navigation to the initial destination or a specific [Destination.Fragment] without clearing history.
	 */
	fun reset(destination: Destination.Fragment? = null) = reset(destination, false)

	/**
	 * Navigate to the home screen, preserving the existing home fragment if it's
	 * already in the back stack. This avoids recreating and reloading the home screen.
	 */
	fun goHome()
}

class NavigationRepositoryImpl(
	private val defaultDestination: Destination.Fragment,
) : NavigationRepository {
	private val fragmentHistory = Stack<Destination.Fragment>()
	private var firstScreenIsHome = true

	private val _currentAction = MutableSharedFlow<NavigationAction>(1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
	override val currentAction = _currentAction.asSharedFlow()

	override val currentDestination: Destination.Fragment?
		get() = fragmentHistory.lastOrNull()

	@OptIn(ExperimentalCoroutinesApi::class)
	override fun onActionHandled(action: NavigationAction) {
		// Only when it is still the last one: a newer action must still reach a later collector.
		if (_currentAction.replayCache.lastOrNull() === action) _currentAction.resetReplayCache()
	}

	override val pendingAction: NavigationAction? get() = _currentAction.replayCache.lastOrNull()

	override fun restore(screens: List<Destination.Fragment>) {
		if (screens.isEmpty() || fragmentHistory.isNotEmpty() || pendingAction != null) return

		Timber.i("Restoring ${screens.size} screens")
		// The first screen is the view's root, never in fragmentHistory (#213)
		firstScreenIsHome = screens.first().fragment == defaultDestination.fragment
		fragmentHistory.addAll(screens.drop(1))
	}

	override fun navigate(destination: Destination, replace: Boolean) {
		Timber.i("Navigating to $destination (via navigate function)")
		val action = when (destination) {
			is Destination.Fragment -> NavigationAction.NavigateFragment(destination, true, replace, false)
		}
		if (destination is Destination.Fragment) {
			if (replace && fragmentHistory.isNotEmpty()) fragmentHistory[fragmentHistory.lastIndex] = destination
			else fragmentHistory.push(destination)
		}
		_currentAction.tryEmit(action)
	}

	override val canGoBack: Boolean get() = fragmentHistory.isNotEmpty()

	override fun goBack(): Boolean {
		if (fragmentHistory.empty()) return false

		Timber.i("Navigating back")
		fragmentHistory.pop()
		_currentAction.tryEmit(NavigationAction.GoBack)
		return true
	}

	override fun reset(destination: Destination.Fragment?, clearHistory: Boolean) {
		fragmentHistory.clear()
		val actualDestination = destination ?: defaultDestination
		// The view keeps the first screen of a cleared history as its root: goHome() goes back to it
		if (clearHistory) firstScreenIsHome = actualDestination.fragment == defaultDestination.fragment
		_currentAction.tryEmit(NavigationAction.NavigateFragment(actualDestination, true, false, clearHistory))
		Timber.i("Navigating to $actualDestination (via reset, clearHistory=$clearHistory)")
	}

	override fun goHome() {
		// The first screen (Home after start-up) is the view's root, never in fragmentHistory (#213)
		if (!firstScreenIsHome) {
			// Opened on another screen (a launcher row's title, a voice search): Home isn't there to go back to
			Timber.i("goHome: opening home screen")
			reset(defaultDestination, clearHistory = true)
			return
		}

		if (fragmentHistory.isEmpty()) {
			Timber.i("goHome: already on home screen")
			return
		}

		// Back to the Home kept in the view, and nothing left for Back to pop
		fragmentHistory.clear()
		_currentAction.tryEmit(NavigationAction.PopToFirst)
		Timber.i("goHome: popping back to home screen")
	}
}

