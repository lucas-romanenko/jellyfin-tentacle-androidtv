package org.jellyfin.androidtv.ui.startup

import android.content.Intent
import org.jellyfin.androidtv.auth.repository.Session

/**
 * Android ended the app's process in the background and the launcher icon opens it again (#278).
 * MainActivity comes back with the screens it had, and the person goes back to the page they were
 * on, like the icon while the process still lives ([resumesRunningTask]), when the person signed
 * in now is the one whose screens they are. Otherwise Home, as before.
 */
object SavedScreens {
	/** The key MainActivity saves the screens' owner under ([owner]). */
	const val KEY_OWNER = "tentacle.screens.owner"

	/**
	 * Set by StartupActivity when it opens MainActivity without a new Home: the owner whose saved
	 * screens may come back. Read once by the next MainActivity ([take]).
	 */
	@Volatile
	var resumeFor: String? = null

	fun take(): String? = resumeFor.also { resumeFor = null }

	/** Who the screens belong to: the server and the user, never one person's page for another. */
	fun owner(session: Session?): String? = session?.let { "${it.serverId}/${it.userId}" }
}

/**
 * Whether StartupActivity may leave the saved screens to come back instead of opening Home: a plain
 * start from the launcher icon on top of the app's own earlier screens (not the task's root), with
 * nothing asked for (a card, a search, the update notification) and the signed-in person found
 * without the user selection (a pick, a PIN or a sign-in opens Home).
 */
internal fun leavesSavedScreens(
	action: String?,
	categories: Set<String>?,
	isTaskRoot: Boolean,
	destinationRequested: Boolean,
	updateRequested: Boolean,
	userPicked: Boolean,
): Boolean = !isTaskRoot &&
	!destinationRequested &&
	!updateRequested &&
	!userPicked &&
	action == Intent.ACTION_MAIN &&
	categories.orEmpty().any { it == Intent.CATEGORY_LAUNCHER || it == Intent.CATEGORY_LEANBACK_LAUNCHER }

/**
 * Whether MainActivity keeps the screens Android gave back: StartupActivity left them for
 * [resumeFor], the process had ended ([processEnded]) and they were saved by that same person
 * ([savedOwner]). A different or missing owner means Home.
 */
internal fun keepsSavedScreens(resumeFor: String?, processEnded: Boolean, savedOwner: String?): Boolean =
	resumeFor != null && processEnded && savedOwner == resumeFor
