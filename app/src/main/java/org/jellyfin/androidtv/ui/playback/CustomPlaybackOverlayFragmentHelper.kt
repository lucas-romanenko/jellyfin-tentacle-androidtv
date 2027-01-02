package org.jellyfin.androidtv.ui.playback

import android.view.View
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.model.DataRefreshService
import org.jellyfin.androidtv.data.repository.ItemMutationRepository
import org.jellyfin.androidtv.ui.GuideChannelHeader
import org.jellyfin.androidtv.ui.asTimerInfoDto
import org.jellyfin.androidtv.ui.livetv.TvManager
import org.jellyfin.androidtv.util.apiclient.ReportingHelper
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.koin.android.ext.android.inject
import timber.log.Timber
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID
import java.util.function.Consumer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

fun CustomPlaybackOverlayFragment.toggleFavorite() {
	val header = mSelectedProgramView as? GuideChannelHeader
	val channel = header?.channel ?: return

	val itemMutationRepository by inject<ItemMutationRepository>()
	val dataRefreshService by inject<DataRefreshService>()

	lifecycleScope.launch {
		runCatching {
			val userData = itemMutationRepository.setFavorite(
				item = header.channel.id,
				favorite = !(channel.userData?.isFavorite ?: false)
			)

			header.channel = header.channel.copy(userData = userData)
			header.findViewById<View>(R.id.favImage).isVisible = userData.isFavorite
			dataRefreshService.lastFavoriteUpdate = Instant.now()
		}
	}
}

fun CustomPlaybackOverlayFragment.refreshSelectedProgram() {
	val api by inject<ApiClient>()
	val id = mSelectedProgram?.id ?: return

	lifecycleScope.launch {
		runCatching {
			val item = withContext(Dispatchers.IO) {
				api.userLibraryApi.getItem(id).content
			}
			// Focus moved on meanwhile: a slower answer for an earlier programme must not replace
			// it, or OK and Record would act on that one (as in the main guide)
			if (mSelectedProgram?.id == id) mSelectedProgram = item
		}.onFailure { error ->
			// The player closed while this ran: it's gone, there is nothing to redraw (#181)
			error.rethrowIfCancelled()
			Timber.e(error, "Unable to get program details")
		}

		if (mSelectedProgram?.id == id) detailUpdateInternal()
	}
}

/**
 * Plays [id] after a channel switch. The previous channel was just stopped: its stream is
 * opened only once the server has handled that stop, so the provider never sees two
 * connections at once (one-connection accounts) and the late stop can't release the new
 * channel's stream (#50). Until then another channel may be picked: only the last one is opened.
 */
fun CustomPlaybackOverlayFragment.playChannel(id: UUID) {
	val api by inject<ApiClient>()
	val playbackControllerContainer by inject<PlaybackControllerContainer>()
	val reportingHelper by inject<ReportingHelper>()

	val controller = playbackControllerContainer.playbackController
	controller?.switchingToChannel = id

	lifecycleScope.launch {
		runCatching {
			withContext(Dispatchers.IO) {
				api.userLibraryApi.getItem(id).content
			}
		}.fold(
			onSuccess = { channel ->
				reportingHelper.whenStopReported(this@playChannel) {
					if (controller?.switchingToChannel != id) return@whenStopReported
					controller.switchingToChannel = null
					controller.resetPlayerErrors()
					controller.setItems(listOf(channel))
					controller.play(0)
				}
			},
			onFailure = {
				// Back pressed while this request ran: the player is gone, nothing to tell.
				it.rethrowIfCancelled()
				if (controller?.switchingToChannel != id) return@fold
				Toast.makeText(
					requireContext(),
					getString(R.string.msg_video_playback_error),
					Toast.LENGTH_LONG
				).show()

				closePlayer()
			},
		)
	}
}

fun CustomPlaybackOverlayFragment.cancelTimer(id: String) {
	val api by inject<ApiClient>()
	val playbackControllerContainer by inject<PlaybackControllerContainer>()

	lifecycleScope.launch {
		runCatching {
			withContext(Dispatchers.IO) {
				api.liveTvApi.cancelTimer(id)
			}
		}.fold(
			onSuccess = {
				Toast.makeText(
					requireContext(),
					getString(R.string.msg_recording_cancelled),
					Toast.LENGTH_LONG
				).show()
				playbackControllerContainer.playbackController?.updateTvProgramInfo()
				TvManager.forceReload()
			},
			onFailure = {
				// Back pressed while this request ran: the player is gone, nothing to tell.
				it.rethrowIfCancelled()
				Toast.makeText(
					requireContext(),
					getString(R.string.msg_unable_to_cancel),
					Toast.LENGTH_LONG
				).show()
			},
		)
	}
}

fun CustomPlaybackOverlayFragment.cancelSeriesTimer(id: String) {
	val api by inject<ApiClient>()
	val playbackControllerContainer by inject<PlaybackControllerContainer>()

	lifecycleScope.launch {
		runCatching {
			withContext(Dispatchers.IO) {
				api.liveTvApi.cancelSeriesTimer(id)
			}
		}.fold(
			onSuccess = {
				Toast.makeText(
					requireContext(),
					getString(R.string.msg_recording_cancelled),
					Toast.LENGTH_LONG
				).show()
				playbackControllerContainer.playbackController?.updateTvProgramInfo()
				TvManager.forceReload()
			},
			onFailure = {
				// Back pressed while this request ran: the player is gone, nothing to tell.
				it.rethrowIfCancelled()
				Toast.makeText(
					requireContext(),
					getString(R.string.msg_unable_to_cancel),
					Toast.LENGTH_LONG
				).show()
			},
		)
	}
}

/** Reads what is on [channelId] now and hands it to [action]; says so when there is nothing to record. */
fun CustomPlaybackOverlayFragment.withProgramOnNow(channelId: UUID, action: Consumer<BaseItemDto>) {
	val api by inject<ApiClient>()

	lifecycleScope.launch {
		val program = runCatching {
			withContext(Dispatchers.IO) { api.liveTvApi.getChannel(channelId).content }
		}.onFailure { error ->
			error.rethrowIfCancelled()
			Timber.w(error, "Unable to read what is on now")
		}.getOrNull()?.let { channel -> programToRecord(channel, LocalDateTime.now()) }

		if (program != null) action.accept(program)
		else Toast.makeText(requireContext(), getString(R.string.msg_unable_to_create_recording), Toast.LENGTH_LONG).show()
	}
}

fun CustomPlaybackOverlayFragment.recordProgram(program: BaseItemDto, isSeries: Boolean) {
	val api by inject<ApiClient>()
	val playbackControllerContainer by inject<PlaybackControllerContainer>()

	lifecycleScope.launch {
		runCatching {
			withContext(Dispatchers.IO) {
				// Ask for the defaults of this programme (as the guide popup does). The
				// programme-less defaults carry DateTime.MinValue start/end dates, which
				// come back from the SDK as local time and are sent as "0000-12-31T…" on
				// any device west of UTC — Jellyfin rejects that with 400.
				val defaultTimer by api.liveTvApi.getDefaultTimer(program.id.toString())

				if (isSeries) {
					api.liveTvApi.createSeriesTimer(defaultTimer.copy(programId = program.id.toString()))
				} else {
					api.liveTvApi.createTimer(defaultTimer.asTimerInfoDto().copy(programId = program.id.toString()))
				}
			}
		}.fold(
			onSuccess = {
				Toast.makeText(
					requireContext(),
					getString(R.string.msg_set_to_record),
					Toast.LENGTH_LONG
				).show()
				playbackControllerContainer.playbackController?.updateTvProgramInfo()
				TvManager.forceReload()
			},
			onFailure = {
				// Back pressed while this request ran: the player is gone, nothing to tell.
				it.rethrowIfCancelled()
				Toast.makeText(
					requireContext(),
					getString(R.string.msg_unable_to_create_recording),
					Toast.LENGTH_LONG
				).show()
			}
		)
	}
}

fun CustomPlaybackOverlayFragment.askToSkip(position: Duration, segmentType: MediaSegmentType) {
	// Post to main thread since this is called from ExoPlayer's playback thread
	lifecycleScope.launch(Dispatchers.Main) {
		val playbackController = playbackController
		
		// Only show "Play Next Episode" for OUTRO segments
		val isOutro = segmentType == MediaSegmentType.OUTRO
		val hasNextEpisode = playbackController?.hasNextItem() == true
		val nextEpisode = playbackController?.nextItem
		
		if (isOutro && hasNextEpisode && nextEpisode != null) {
			// Show "Play Next Episode" button for outro segments
			binding.skipOverlay.targetPosition = position
			binding.skipOverlay.nextEpisodeTitle = nextEpisode.name
			binding.skipOverlay.episodeEndPosition = null
			
			binding.skipOverlay.onPlayNext = {
				playbackController.next()
			}
		} else {
			// Regular skip behavior for intros, recaps, etc.
			binding.skipOverlay.targetPosition = position
			binding.skipOverlay.segmentType = segmentType.name
		}
	}
}

fun CustomPlaybackOverlayFragment.loadCastForItem(
	item: BaseItemDto,
	onComplete: (List<org.jellyfin.sdk.model.api.BaseItemPerson>) -> Unit
) {
	val api by inject<ApiClient>()

	val itemPeople = item.people
	if (!itemPeople.isNullOrEmpty()) {
		onComplete(itemPeople)
		return
	}

	if (item.type == org.jellyfin.sdk.model.api.BaseItemKind.EPISODE && item.seriesId != null) {
		lifecycleScope.launch {
			runCatching {
				withContext(Dispatchers.IO) {
					api.userLibraryApi.getItem(item.seriesId!!).content
				}
			}.fold(
				onSuccess = { series ->
					val seriesPeople = series.people ?: emptyList()
					onComplete(seriesPeople)
				},
				onFailure = { error ->
					error.rethrowIfCancelled()
					Timber.e(error, "Failed to load series cast")
					onComplete(emptyList())
				}
			)
		}
	} else {
		onComplete(emptyList())
	}
}
