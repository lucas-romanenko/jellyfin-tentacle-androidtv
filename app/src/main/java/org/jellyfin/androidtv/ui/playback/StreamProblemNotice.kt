package org.jellyfin.androidtv.ui.playback

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.data.repository.TentacleRepository
import org.jellyfin.androidtv.data.repository.shouldShowNotice
import org.jellyfin.androidtv.data.repository.streamProblemNotice
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * A film or episode that won't play: the Tentacle server's plain reason (subscription ended,
 * not available right now, connection in use, service not answering) instead of only the
 * player's "can't play". Asked from the server on the first error of an item and again when the
 * player gives up; nothing shows when the server doesn't know (or isn't a Tentacle server).
 * Runs on the app's context, so it still shows after the player has closed.
 */
object StreamProblemNotice : KoinComponent {
	private val tentacleRepository by inject<TentacleRepository>()
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

	private var lastText: String? = null
	private var lastShownMs = 0L

	/**
	 * Playback of [itemId] failed: show the server's reason if it has one. [final]: the player
	 * gave up, so the reason shows again even if it was shown moments ago (it is the last word).
	 */
	@JvmStatic
	fun onPlaybackError(context: Context?, itemId: String?, final: Boolean) {
		val app = context?.applicationContext ?: return
		if (itemId.isNullOrBlank()) return
		scope.launch {
			val text = streamProblemNotice(tentacleRepository.getStreamProblem(itemId)) ?: return@launch
			val now = SystemClock.elapsedRealtime()
			if (!final && !shouldShowNotice(text, lastText, lastShownMs, now)) return@launch
			lastText = text
			lastShownMs = now
			Toast.makeText(app, text, Toast.LENGTH_LONG).show()
		}
	}
}
