package org.jellyfin.androidtv.ui.playback.overlay.action

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.playback.PlaybackController
import org.jellyfin.androidtv.ui.playback.overlay.CustomPlaybackTransportControlGlue
import org.jellyfin.androidtv.ui.playback.overlay.VideoPlayerAdapter
import org.jellyfin.androidtv.ui.playback.SubtitleExtra
import org.jellyfin.androidtv.ui.playback.pickSubtitle
import org.jellyfin.androidtv.ui.playback.pickTentacleExtra
import org.jellyfin.androidtv.ui.playback.tentacleExtraLabel
import org.jellyfin.androidtv.ui.playback.tentacleSubtitleExtras
import org.jellyfin.sdk.model.api.MediaStreamType
import timber.log.Timber

class ClosedCaptionsAction(
	context: Context,
	customPlaybackTransportControlGlue: CustomPlaybackTransportControlGlue,
) : CustomAction(context, customPlaybackTransportControlGlue) {
	private var popup: PopupMenu? = null
	private var extras: List<SubtitleExtra> = emptyList()

	init {
		initializeWithIcon(R.drawable.ic_select_subtitle)
	}

	override fun handleClickAction(
		playbackController: PlaybackController,
		videoPlayerAdapter: VideoPlayerAdapter,
		context: Context,
		view: View,
	) {
		if (playbackController.currentStreamInfo == null) {
			Timber.w("StreamInfo null trying to obtain subtitles")
			Toast.makeText(context, "Unable to obtain subtitle info", Toast.LENGTH_LONG).show()
			return
		}

		videoPlayerAdapter.leanbackOverlayFragment.setFading(false)
		removePopup()
		popup = PopupMenu(context, view, Gravity.END).apply {
			with(menu) {
				var order = 0
				add(0, -1, order++, context.getString(R.string.lbl_none)).apply {
					isChecked = playbackController.subtitleStreamIndex == -1
				}

				for (sub in playbackController.currentMediaSource.mediaStreams.orEmpty()) {
					if (sub.type != MediaStreamType.SUBTITLE) continue

					add(0, sub.index, order++, sub.displayTitle).apply {
						isChecked = sub.index == playbackController.subtitleStreamIndex
					}
				}

				// Subtitles Tentacle got ready since the title opened (#251): picking one reopens with it
				for (sub in playbackController.tentacleSubs.arrived) {
					val name = sub.language?.let { playbackController.tentacleSubs.prefs?.name(it) } ?: continue
					add(0, sub.index, order++, name)
				}

				setGroupCheckable(0, true, false)

				// Tentacle's entries: getting ready, Get, Subtitles wrong? Get another
				extras = playbackController.tentacleSubtitleExtras()
				extras.forEachIndexed { i, extra ->
					add(1, EXTRA_ID_BASE - i, order++, playbackController.tentacleExtraLabel(extra))
				}
			}
			setOnDismissListener {
				videoPlayerAdapter.leanbackOverlayFragment.setFading(true)
				popup = null
			}
			setOnMenuItemClickListener { item ->
				val extra = if (item.groupId == 1) extras.getOrNull(EXTRA_ID_BASE - item.itemId) else null
				if (extra != null) playbackController.pickTentacleExtra(extra)
				else playbackController.pickSubtitle(item.itemId)
				true
			}
		}
		popup?.show()
	}

	fun removePopup() {
		popup?.dismiss()
	}

	private companion object {
		// Menu ids of Tentacle's entries: below every track index and None (-1)
		const val EXTRA_ID_BASE = -1000
	}
}
