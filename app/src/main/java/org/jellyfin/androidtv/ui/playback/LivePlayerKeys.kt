@file:JvmName("LivePlayerKeys")

package org.jellyfin.androidtv.ui.playback

import android.view.KeyEvent
import java.util.UUID

/** Play, pause and the key that does both. */
fun isPlayPauseKey(keyCode: Int): Boolean = when (keyCode) {
	KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> true
	else -> false
}

/**
 * The channel PLAY (or PLAY/PAUSE) goes to with the guide open over the picture: the [selected] one,
 * as in the full guide. Null on the channel already [playing], and for other keys: they do what
 * they do without the guide.
 */
fun channelForPlayKey(keyCode: Int, selected: UUID?, playing: UUID?): UUID? = when (keyCode) {
	KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> selected?.takeIf { it != playing }
	else -> null
}

/** Whether a key opens the guide over the picture: MENU or a gamepad's Y, on a live channel only. */
fun opensLiveGuide(keyCode: Int, isLiveTv: Boolean): Boolean =
	isLiveTv && (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_BUTTON_Y)
