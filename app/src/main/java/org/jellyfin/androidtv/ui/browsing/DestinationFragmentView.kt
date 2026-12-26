package org.jellyfin.androidtv.ui.browsing

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.core.os.BundleCompat
import androidx.core.os.ParcelCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.FragmentFactory
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import androidx.lifecycle.Lifecycle
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.discover.DiscoverFragment
import org.jellyfin.androidtv.ui.home.HomeFragment
import org.jellyfin.androidtv.ui.livetv.multiview.MultiViewFragment
import org.jellyfin.androidtv.ui.navigation.Destination
import org.jellyfin.androidtv.ui.navigation.NavigationAction
import org.jellyfin.androidtv.ui.playback.CustomPlaybackOverlayFragment
import org.jellyfin.androidtv.ui.player.video.VideoPlayerFragment
import timber.log.Timber
import java.util.Stack

private class HistoryEntry(
	val name: Class<out Fragment>,
	val arguments: Bundle = bundleOf(),

	var fragment: Fragment? = null,
	var savedState: Fragment.SavedState? = null,
) : Parcelable {
	override fun describeContents(): Int = 0

	override fun writeToParcel(dest: Parcel, flags: Int) {
		dest.writeString(name.name)
		dest.writeBundle(arguments)
		dest.writeParcelable(savedState, 0)
	}

	companion object CREATOR : Parcelable.Creator<HistoryEntry> {
		@Suppress("UNCHECKED_CAST")
		override fun createFromParcel(parcel: Parcel): HistoryEntry = HistoryEntry(
			name = Class.forName(parcel.readString()!!) as Class<out Fragment>,
			arguments = parcel.readBundle(this::class.java.classLoader)!!,
			fragment = null,
			savedState = ParcelCompat.readParcelable(parcel, this::class.java.classLoader, Fragment.SavedState::class.java)!!,
		)

		override fun newArray(size: Int): Array<HistoryEntry?> = arrayOfNulls(size)
	}
}

class DestinationFragmentView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
	private companion object {
		private const val FRAGMENT_TAG_CONTENT = "content"
		private const val BUNDLE_SUPER = "super"
		private const val BUNDLE_HISTORY = "history"
	}

	private val fragmentManager by lazy {
		FragmentManager.findFragmentManager(this)
	}

	private val container by lazy {
		FragmentContainerView(context).also { view ->
			view.id = R.id.container
			addView(view)
		}
	}

	private val history = Stack<HistoryEntry>()

	// A cleared history (a start on Home, a launcher card) since this view was made
	private var startedOver = false

	/** This view is made again from its saved state in a new process: without the players. */
	var processEnded = false

	/** The screens in the history, the first one first. */
	val screens: List<Destination.Fragment>
		get() = history.map { Destination.Fragment(it.name.kotlin, it.arguments) }

	fun navigate(action: NavigationAction.NavigateFragment) {
		val entry = HistoryEntry(action.destination.fragment.java, action.destination.arguments)

		// Create the base transaction so we can mutate everything at once
		val transaction = fragmentManager.beginTransaction()

		if (action.clear) {
			// Clear all current fragments from the history before adding the new entry
			history.mapNotNull { it.fragment }.forEach { transaction.remove(it) }
			history.clear()
			history.push(entry)
			startedOver = true
		} else if (action.replace && action.addToBackStack && history.isNotEmpty()) {
			// Remove the top-most entry before replacing it with the next
			val currentFragment = history[history.size - 1].fragment
			if (currentFragment != null) transaction.remove(currentFragment)
			history[history.size - 1] = entry
		} else {
			// Add to the end of the history
			saveCurrentFragmentState()
			history.push(entry)
		}

		activateHistoryEntry(entry, transaction)
	}

	fun goBack(): Boolean {
		// Require at least 2 items (current & previous) to go back
		if (history.size < 2) return false

		// Create the base transaction so we can mutate everything at once
		val transaction = fragmentManager.beginTransaction()

		// Remove current entry
		val currentEntry = history.pop()

		// Make sure to remove the associated fragment
		val currentFragment = currentEntry.fragment
		if (currentFragment != null) transaction.remove(currentFragment)

		// Read & set previous entry
		val entry = history.last()
		activateHistoryEntry(entry, transaction)

		return true
	}

	fun popToFirst(): Boolean {
		// Require at least 2 items to pop anything
		if (history.size < 2) return false

		val transaction = fragmentManager.beginTransaction()

		// Remove all entries above the first (home)
		while (history.size > 1) {
			val entry = history.pop()
			entry.fragment?.let { transaction.remove(it) }
		}

		// Reattach the first entry (home)
		val entry = history.last()
		activateHistoryEntry(entry, transaction)

		return true
	}

	private fun saveCurrentFragmentState() {
		if (history.isEmpty()) return

		// Update the top-most history entry with state from current fragment
		val fragment = requireNotNull(fragmentManager.findFragmentByTag(FRAGMENT_TAG_CONTENT))
		history[history.size - 1].savedState = fragmentManager.saveFragmentInstanceState(fragment)
	}

	@SuppressLint("CommitTransaction")
	private fun activateHistoryEntry(
		entry: HistoryEntry,
		transaction: FragmentTransaction,
	) {
		var fragment = entry.fragment

		// Create if there is no existing fragment
		if (fragment == null) {
			fragment = fragmentManager.fragmentFactory.instantiate(context.classLoader, entry.name.name).apply {
				setInitialSavedState(entry.savedState)
			}
			entry.fragment = fragment
		}

		// Update arguments
		fragment.arguments = entry.arguments

		transaction.apply {
			// Set options
			setReorderingAllowed(true)
			setCustomAnimations(R.anim.fade_in, R.anim.fade_out, R.anim.fade_in, R.anim.fade_out)

			// Detach the current fragment, or hide Home while a screen opened from it is on top
			val current = fragmentManager.findFragmentByTag(FRAGMENT_TAG_CONTENT)
			if (current != null && current !== fragment) {
				val staysInHistory = history.any { it.fragment === current }
				if (keepsViewWhileCovered(current::class.java, staysInHistory)) {
					hide(current)
					// Paused, so its RESUMED work (polls, the hero trailer) stops while covered
					setMaxLifecycle(current, Lifecycle.State.STARTED)
				} else {
					detach(current)
				}
			}

			// Show, attach or add the next fragment
			when {
				fragment.isHidden -> {
					show(fragment)
					setMaxLifecycle(fragment, Lifecycle.State.RESUMED)
				}
				fragment.isDetached -> attach(fragment)
				!fragment.isAdded -> add(container.id, fragment, FRAGMENT_TAG_CONTENT)
			}
		}

		if (fragmentManager.isDestroyed) {
			Timber.w("FragmentManager is already destroyed")
		} else if (fragmentManager.isStateSaved) {
			transaction.commitAllowingStateLoss()
		} else {
			transaction.commit()
		}
	}

	override fun onSaveInstanceState(): Parcelable {
		// Always retrieve current state before writing
		saveCurrentFragmentState()

		// Save state
		return bundleOf(
			BUNDLE_SUPER to super.onSaveInstanceState(),
			BUNDLE_HISTORY to ArrayList(history),
		)
	}

	override fun onRestoreInstanceState(state: Parcelable?) {
		// Ignore if not a bundle
		if (state !is Bundle) return super.onRestoreInstanceState(state)

		// Call parent
		@Suppress("DEPRECATION")
		val parent = state.getParcelable<Parcelable>(BUNDLE_SUPER)
		super.onRestoreInstanceState(parent)

		// The app was started anew (Home, or what a launcher card opens) before Android gave the
		// saved screens back: they covered that screen. Drop them, and what came back with them.
		if (startedOver) {
			val transaction = fragmentManager.beginTransaction()
			fragmentManager.fragments
				.filter { it.tag == FRAGMENT_TAG_CONTENT && history.none { entry -> entry.fragment === it } }
				.forEach { transaction.remove(it) }
			transaction.commitAllowingStateLoss()
			return
		}

		// Restore history
		val savedHistory = BundleCompat.getParcelableArrayList(state, BUNDLE_HISTORY, HistoryEntry::class.java)
		if (savedHistory != null) {
			history.clear()
			// A player has nothing left to play: back to the screen it was opened from
			history.addAll(savedHistory.filterNot { processEnded && endsWithTheProcess(it.name) })
			if (history.isNotEmpty()) {
				val transaction = fragmentManager.beginTransaction()
				// A Home kept hidden under the last screen came back with the activity, but the
				// history makes a new one: drop it, or it lived on unseen.
				fragmentManager.fragments
					.filter { it.tag == FRAGMENT_TAG_CONTENT && (it.isHidden || it::class.java == Fragment::class.java) }
					.forEach { transaction.remove(it) }
				activateHistoryEntry(history.last(), transaction)
			}
		}
	}
}

/** The players: what they play (the queue, the server's session) is gone with the process. */
internal fun endsWithTheProcess(screen: Class<out Fragment>): Boolean =
	CustomPlaybackOverlayFragment::class.java.isAssignableFrom(screen) ||
		screen == VideoPlayerFragment::class.java ||
		screen == MultiViewFragment::class.java

/** Makes an empty fragment for each player ([endsWithTheProcess]). */
internal class NoPlayersFragmentFactory : FragmentFactory() {
	override fun instantiate(classLoader: ClassLoader, className: String): Fragment =
		if (endsWithTheProcess(loadFragmentClass(classLoader, className))) Fragment()
		else super.instantiate(classLoader, className)
}

/**
 * Whether a fragment covered by the next screen keeps its view (hidden and paused) instead of
 * being detached, which destroys the view. Home: building its view again on every Back from
 * a details page took 1.3 to 1.5 s on a TV (one 800 ms frame), and its rows, focused card and
 * scroll position live on in the kept view. It catches up with changes made meanwhile when it
 * resumes (HomeRowsFragment.onResume). Discover: its rows, their scroll and the focused card
 * live only in its Compose view, so a detach sent Back from a trailer to the top of a reloaded
 * page. A fragment leaving the history is detached as before.
 */
internal fun keepsViewWhileCovered(covered: Class<out Fragment>, staysInHistory: Boolean): Boolean =
	staysInHistory && (covered == HomeFragment::class.java || covered == DiscoverFragment::class.java)
