package org.jellyfin.androidtv.ui.playback

import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.ui.playback.segment.MediaSegmentAction
import org.jellyfin.androidtv.ui.home.mediabar.SponsorBlockApi
import org.jellyfin.androidtv.ui.livetv.getOrNullUnlessCancelled
import org.jellyfin.androidtv.ui.playback.segment.MediaSegmentRepository
import org.jellyfin.androidtv.ui.playback.segment.follow
import org.jellyfin.androidtv.ui.playback.segment.forPlayStart
import org.jellyfin.androidtv.ui.playback.segment.SKIP_CHOICE_WAIT_MS
import org.jellyfin.androidtv.data.repository.TentacleRepository
import org.jellyfin.androidtv.ui.playback.segment.sponsorBlockCategories
import org.jellyfin.androidtv.ui.playback.segment.sponsorBlockSegmentType
import org.jellyfin.androidtv.ui.playback.segment.sponsorBlockToMediaSegments
import org.jellyfin.androidtv.ui.playback.segment.youtubeVideoId
import org.jellyfin.androidtv.util.sdk.end
import org.jellyfin.androidtv.util.sdk.start
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaSegmentDto
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.koin.android.ext.android.inject
import timber.log.Timber
import java.util.UUID

fun PlaybackController.getLiveTvChannel(
	id: UUID,
	callback: (channel: BaseItemDto) -> Unit,
) {
	val api by fragment.inject<ApiClient>()

	fragment.lifecycleScope.launch {
		runCatching {
			withContext(Dispatchers.IO) {
				api.liveTvApi.getChannel(id).content
			}
		}.onSuccess { channel ->
			callback(channel)
		}
	}
}

/**
 * Whether [item] is still recording, as the server has it now ([isRecordingInProgress]); an
 * unreadable answer counts as finished, so the player ends as for any finished stream.
 */
fun PlaybackController.isStillRecording(
	item: BaseItemDto?,
	callback: (stillRecording: Boolean) -> Unit,
) {
	val api by fragment.inject<ApiClient>()
	val id = item?.id ?: return callback(false)

	fragment.lifecycleScope.launch {
		val fresh = runCatching {
			withContext(Dispatchers.IO) { api.userLibraryApi.getItem(itemId = id).content }
		}.onFailure { Timber.w(it, "Could not read whether %s still records", id) }.getOrNull()
		callback(isRecordingInProgress(fresh))
	}
}

/**
 * The plugin's list of a recording in progress at [url] (#253), asked again each second while a
 * Watch live or a resume waits for it to catch up ([growingListWaits]); [callback] gets the list
 * when it has something in it, else null (keep Jellyfin's remux). Runs on the player's screen, so
 * it ends with it.
 */
fun PlaybackController.findGrowingList(
	url: String,
	live: Boolean,
	startMs: Long,
	callback: (list: GrowingList?) -> Unit,
) {
	val tentacle by fragment.inject<TentacleRepository>()
	val started = System.currentTimeMillis()

	fragment.lifecycleScope.launch {
		var list = tentacle.growingList(url)
		while (list != null && growingListWaits(list, live, startMs, System.currentTimeMillis() - started)) {
			kotlinx.coroutines.delay(1_000)
			list = tentacle.growingList(url) ?: break
		}
		val use = list != null && (list.segments > 0)
		Timber.i("Growing recording list: %s", list?.let { "${it.segments} segments, caught up ${it.caughtUp}, ended ${it.ended}" } ?: "none")
		callback(if (use) list else null)
	}
}

/**
 * The playlist with the playing channel's current programme taken from [fresh], the channel as the
 * server has it now: a timer just created or cancelled shows on the Record button and decides
 * what its next press does (#123). Anything else playing is left as it is.
 */
fun withRefreshedProgram(items: List<BaseItemDto>, index: Int, fresh: BaseItemDto): List<BaseItemDto> {
	val playing = items.getOrNull(index)
	if (playing == null || playing.id != fresh.id) return items
	return items.toMutableList().also { it[index] = playing.copy(currentProgram = fresh.currentProgram) }
}

@OptIn(UnstableApi::class)
fun PlaybackController.disableDefaultSubtitles() {
	Timber.i("Disabling non-baked subtitles")

	with(mVideoManager.mExoPlayer.trackSelector!!) {
		parameters = parameters.buildUpon()
			.clearOverridesOfType(C.TRACK_TYPE_TEXT)
			.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
			.build()
	}
}

@OptIn(UnstableApi::class)
@JvmOverloads
fun PlaybackController.setSubtitleIndex(index: Int, force: Boolean = false) {
	Timber.i("Switching subtitles from index ${mCurrentOptions.subtitleStreamIndex} to $index")

	// Already using this subtitle index
	if (mCurrentOptions.subtitleStreamIndex == index && !force) return

	// Disable subtitles
	if (index == -1) {
		mCurrentOptions.subtitleStreamIndex = -1

		if (burningSubs) {
			Timber.i("Disabling subtitle baking")

			val position = stopToReopen()
			burningSubs = false
			play(position, -1)
		} else {
			disableDefaultSubtitles()
		}
	} else if (burningSubs) {
		Timber.i("Restarting playback to disable subtitle baking")

		// If we're currently burning subs and want to switch streams we need some special behavior
		// to stop the current baked subs. We can just stop & start with the new subtitle index for that
		val position = stopToReopen()
		burningSubs = false
		mCurrentOptions.subtitleStreamIndex = index
		play(position, index)
	} else {
		val mediaSource = currentMediaSource
		val stream = mediaSource.mediaStreams?.firstOrNull { it.type == MediaStreamType.SUBTITLE && it.index == index }
		if (stream == null) {
			Timber.w("Failed to find correct media stream")
			return setSubtitleIndex(-1)
		}

		when (stream.deliveryMethod) {
			SubtitleDeliveryMethod.ENCODE -> {
				Timber.i("Restarting playback for subtitle baking")

				val position = stopToReopen()
				burningSubs = true
				mCurrentOptions.subtitleStreamIndex = index
				play(position, index)
			}

			SubtitleDeliveryMethod.EXTERNAL,
			SubtitleDeliveryMethod.EMBED,
			SubtitleDeliveryMethod.HLS -> {
				// External subtitles need to be resolved differently
				val group = if (stream.deliveryMethod == SubtitleDeliveryMethod.EXTERNAL) {
					mVideoManager.mExoPlayer.currentTracks.groups.firstOrNull { group ->
						// Verify this is a group with a single format (the subtitles) that is added by us. Because ExoPlayer uses a
						// MergingMediaSource, each external subtitle format id is prefixed with its source index (normally starting at 1,
						// increasing for each external subttitle). So we only check the end of the id
						group.length == 1 && group.getTrackFormat(0).id?.endsWith(":JF_EXTERNAL:$index") == true
					}
				} else {
					// The server does not send a reliable index in all cases, so calculate it manually
					val localIndex = mediaSource.mediaStreams.orEmpty()
						.filter { it.type == MediaStreamType.SUBTITLE }
						.filter { it.deliveryMethod == SubtitleDeliveryMethod.EMBED || it.deliveryMethod == SubtitleDeliveryMethod.HLS }
						.indexOf(stream)
						.takeIf { it != -1 }

					if (localIndex == null) {
						Timber.w("Failed to find local subtitle index")
						return setSubtitleIndex(-1)
					}

					mVideoManager.mExoPlayer.currentTracks.groups
						.filter { it.type == C.TRACK_TYPE_TEXT }
						.filterNot { it.length == 1 && it.getTrackFormat(0).id?.endsWith(":JF_EXTERNAL:$index") == true }
						.getOrNull(localIndex)
				}?.mediaTrackGroup

				if (group == null) {
					Timber.w("Failed to find correct subtitle group for method ${stream.deliveryMethod}")
					return setSubtitleIndex(-1)
				}

				Timber.i("Enabling subtitle group $index via method ${stream.deliveryMethod}")
				mCurrentOptions.subtitleStreamIndex = index
				with(mVideoManager.mExoPlayer.trackSelector!!) {
					parameters = parameters.buildUpon()
						.clearOverridesOfType(C.TRACK_TYPE_TEXT)
						.addOverride(TrackSelectionOverride(group, 0))
						.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
						.build()
				}
			}

			SubtitleDeliveryMethod.DROP, null -> {
				Timber.i("Dropping subtitles")
				setSubtitleIndex(-1)
			}
		}
	}
}

fun PlaybackController.applyMediaSegments(
	item: BaseItemDto,
	callback: () -> Unit,
) {
	val mediaSegmentRepository by fragment.inject<MediaSegmentRepository>()
	val tentacleRepository by fragment.inject<TentacleRepository>()

	fragment?.clearSkipOverlay()
	fragment.lifecycleScope.launch {
		// The person's Skip intro / Skip credits choice (Tentacle → Subtitles & skipping), asked
		// alongside the segments. Play start waits for it SKIP_CHOICE_WAIT_MS at most after the
		// segments (#255): a slower answer is followed when it comes, for the next play, and this
		// one keeps the device's last choice (kept current by the "watch" push).
		val skipChoice = async { runCatching { tentacleRepository.getSkipChoice() }.getOrNull() }
		// A cancelled request (the player closed meanwhile) ends here instead of starting playback
		val mediaSegments = runCatching {
			mediaSegmentRepository.getSegmentsForItem(item)
		}.getOrNullUnlessCancelled().orEmpty()
		mediaSegmentRepository.follow(skipChoice.forPlayStart(SKIP_CHOICE_WAIT_MS) { mediaSegmentRepository.follow(it) })

		for (mediaSegment in mediaSegments) {
			val action = mediaSegmentRepository.getMediaSegmentAction(mediaSegment)

			when (action) {
				MediaSegmentAction.SKIP -> addSkipAction(mediaSegment)
				MediaSegmentAction.ASK_TO_SKIP -> addAskToSkipAction(mediaSegment)
				MediaSegmentAction.NOTHING -> Unit
			}
		}

		callback()

		// A Tentacle YouTube video without server segments: use SponsorBlock's (#43). Only after
		// playback has started, so the request never delays it, and only for the categories the
		// user acts on (Commercial is "Nothing" by default, so no request is made at all then).
		// Never on top of server segments, which a SponsorBlock plugin on the server may provide.
		val videoId = youtubeVideoId(item.providerIds)
		if (mediaSegments.isEmpty() && videoId != null) {
			val categories = sponsorBlockCategories.filter { category ->
				val type = sponsorBlockSegmentType(category)
				type != null && mediaSegmentRepository.getDefaultSegmentTypeAction(type) != MediaSegmentAction.NOTHING
			}
			if (categories.isEmpty()) return@launch
			val segments = sponsorBlockToMediaSegments(item.id, SponsorBlockApi.getSkipSegments(videoId, categories))
			if (currentlyPlayingItem?.id != item.id) return@launch
			Timber.i("SponsorBlock: ${segments.size} segments for $videoId")
			for (mediaSegment in segments) {
				when (mediaSegmentRepository.getMediaSegmentAction(mediaSegment)) {
					MediaSegmentAction.SKIP -> addSkipAction(mediaSegment)
					MediaSegmentAction.ASK_TO_SKIP -> addAskToSkipAction(mediaSegment)
					MediaSegmentAction.NOTHING -> Unit
				}
			}
		}
	}
}

@OptIn(UnstableApi::class)
private fun PlaybackController.addSkipAction(mediaSegment: MediaSegmentDto) {
	val videoManager = mVideoManager ?: return
	val exoPlayer = videoManager.mExoPlayer ?: return
	
	exoPlayer
		.createMessage { _, _ ->
			// We can't seek directly on the ExoPlayer instance as not all media is seekable
			// the seek function in the PlaybackController checks this and optionally starts a transcode
			// at the requested position
			fragment.lifecycleScope.launch(Dispatchers.Main) {
				// An intro that starts in the first seconds is reached before ExoPlayer knows the
				// file is seekable (an MKV played directly): seeking then rebuilds the stream, which
				// starts over at 0. Wait for it to become seekable, 5 s at most.
				var waited = 0
				while (mVideoManager?.isSeekable() == false && waited < 5000) {
					kotlinx.coroutines.delay(250)
					waited += 250
				}
				seek(mediaSegment.end.inWholeMilliseconds, true)
			}
		}
		// Segments at position 0 will never be hit by ExoPlayer so we need to add a minimum value
		.setPosition(mediaSegment.start.inWholeMilliseconds.coerceAtLeast(1))
		.setDeleteAfterDelivery(false)
		.send()
}

@OptIn(UnstableApi::class)
private fun PlaybackController.addAskToSkipAction(mediaSegment: MediaSegmentDto) {
	val videoManager = mVideoManager ?: return
	val exoPlayer = videoManager.mExoPlayer ?: return
	
	exoPlayer
		.createMessage { _, _ ->
			fragment?.askToSkip(mediaSegment.end, mediaSegment.type)
		}
		// Segments at position 0 will never be hit by ExoPlayer so we need to add a minimum value
		.setPosition(mediaSegment.start.inWholeMilliseconds.coerceAtLeast(1))
		.setDeleteAfterDelivery(false)
		.send()
}
