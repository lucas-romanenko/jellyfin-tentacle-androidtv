package org.jellyfin.androidtv.util.apiclient

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.androidtv.data.compat.StreamInfo
import org.jellyfin.androidtv.data.model.DataRefreshService
import org.jellyfin.androidtv.ui.playback.PlaybackController
import org.jellyfin.androidtv.ui.playback.growingStopPosition
import org.jellyfin.androidtv.ui.playback.isGrowingRecordingSource
import org.jellyfin.androidtv.util.UUIDUtils
import org.jellyfin.androidtv.util.sdk.ApiClientFactory
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.hlsSegmentApi
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.RepeatMode
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import timber.log.Timber
import java.time.Instant

private const val STOP_REPORT_WAIT_MS = 10_000L

class ReportingHelper(
	private val dataRefreshService: DataRefreshService,
	private val api: ApiClient,
	private val apiClientFactory: ApiClientFactory,
) {
	private fun getApiClientForItem(item: BaseItemDto): ApiClient {
		val serverId = UUIDUtils.parseUUID(item.serverId) ?: return api
		return apiClientFactory.getApiClientForServer(serverId) ?: run {
			Timber.w("Failed to create API client for server $serverId, using fallback")
			api
		}
	}
	
	fun reportStart(
		lifecycleOwner: LifecycleOwner,
		playbackController: PlaybackController?,
		item: BaseItemDto,
		streamInfo: StreamInfo,
		position: Long,
		paused: Boolean
	) {
		val growing = isGrowingRecordingSource(item.type, streamInfo.mediaSource)
		val info = PlaybackStartInfo(
			itemId = item.id,
			// No position on a recording still recording: Jellyfin would mark it watched (#239)
			positionTicks = position.takeUnless { growing },
			canSeek = growing || (streamInfo.runTimeTicks ?: 0) > 0,
			isPaused = paused,
			liveStreamId = streamInfo.mediaSource?.liveStreamId,
			playSessionId = streamInfo.playSessionId,
			playMethod = streamInfo.playMethod,
			audioStreamIndex = playbackController?.audioStreamIndex,
			subtitleStreamIndex = playbackController?.subtitleStreamIndex,
			isMuted = false,
			repeatMode = RepeatMode.REPEAT_NONE,
			playbackOrder = PlaybackOrder.DEFAULT,
			mediaSourceId = streamInfo.mediaSourceId,
		)

		lifecycleOwner.lifecycleScope.launch(Dispatchers.IO + NonCancellable) {
			Timber.i("Reporting ${item.name} playback started at $position")
			val itemApi = getApiClientForItem(item)
			runCatching {
				itemApi.playStateApi.reportPlaybackStart(info)
			}.onFailure { error -> Timber.e(error, "Failed to report started playback!") }
		}
	}

	fun reportProgress(
		lifecycleOwner: LifecycleOwner,
		playbackController: PlaybackController?,
		item: BaseItemDto,
		streamInfo: StreamInfo,
		position: Long,
		paused: Boolean
	) {
		val growing = isGrowingRecordingSource(item.type, streamInfo.mediaSource)
		val info = PlaybackProgressInfo(
			itemId = item.id,
			positionTicks = position.takeUnless { growing },
			canSeek = growing || (streamInfo.runTimeTicks ?: 0) > 0,
			isPaused = paused,
			liveStreamId = streamInfo.mediaSource?.liveStreamId,
			playSessionId = streamInfo.playSessionId,
			playMethod = streamInfo.playMethod,
			audioStreamIndex = playbackController?.audioStreamIndex,
			subtitleStreamIndex = playbackController?.subtitleStreamIndex,
			isMuted = false,
			repeatMode = RepeatMode.REPEAT_NONE,
			playbackOrder = PlaybackOrder.DEFAULT,
			mediaSourceId = streamInfo.mediaSourceId,
		)

		lifecycleOwner.lifecycleScope.launch(Dispatchers.IO + NonCancellable) {
			Timber.d("Reporting ${item.name} playback progress at $position")
			val itemApi = getApiClientForItem(item)
			runCatching {
				itemApi.playStateApi.reportPlaybackProgress(info)
			}.onFailure { error -> Timber.w(error, "Failed to report playback progress") }
		}
	}

	private var lastStopReport: Job? = null

	/**
	 * Runs [block] on the main thread once the last stop report has been answered (at most
	 * [STOP_REPORT_WAIT_MS]), unless [lifecycleOwner] is destroyed first.
	 *
	 * A live TV retry must not open the channel again before the server has handled the stop
	 * of the failed attempt. Jellyfin maps each session to one live stream; its stop takes
	 * seconds (it waits for ffmpeg), so the retry's start report was handled first and the late
	 * stop then removed the retry's mapping. Leaving the player before the next progress report
	 * then released nothing, and the tuner kept pulling from the provider for good (#50).
	 */
	fun whenStopReported(lifecycleOwner: LifecycleOwner, block: Runnable) {
		val pending = lastStopReport
		lifecycleOwner.lifecycleScope.launch {
			if (pending != null && pending.isActive) {
				val done = withTimeoutOrNull(STOP_REPORT_WAIT_MS) { pending.join() }
				if (done == null) Timber.w("Stop report not answered after $STOP_REPORT_WAIT_MS ms, continuing")
			}
			block.run()
		}
	}

	/**
	 * Stops the server's encode of [streamInfo] (`DELETE /Videos/ActiveEncodings`) once the stop
	 * report before it is answered. [whenStopReported] then waits for this too, so a retry
	 * starts only after the failed attempt's encode is gone (H1): a stream the server was still
	 * preparing used to start next to the retry's own.
	 */
	fun stopEncoding(lifecycleOwner: LifecycleOwner, item: BaseItemDto, streamInfo: StreamInfo) {
		val playSessionId = streamInfo.playSessionId ?: return
		if (streamInfo.playMethod == PlayMethod.DIRECT_PLAY) return

		val pending = lastStopReport
		lastStopReport = lifecycleOwner.lifecycleScope.launch(Dispatchers.IO + NonCancellable) {
			if (pending != null && pending.isActive) withTimeoutOrNull(STOP_REPORT_WAIT_MS) { pending.join() }
			Timber.i("Stopping the server's encode of ${item.name}")
			val itemApi = getApiClientForItem(item)
			runCatching {
				itemApi.hlsSegmentApi.stopEncodingProcess(itemApi.deviceInfo.id, playSessionId)
			}.onFailure { error -> Timber.w(error, "Failed to stop the server's encode") }
		}
	}

	fun reportStopped(lifecycleOwner: LifecycleOwner, item: BaseItemDto, streamInfo: StreamInfo, position: Long?) =
		reportStopped(lifecycleOwner, item, streamInfo, position, false)

	/**
	 * [growing]: a recording still recording (#239). Jellyfin would take any stop of an item
	 * without a runtime as "watched to the end", so the stop is reported as failed (Jellyfin then
	 * leaves the person's data alone; the encode and session still end) and the position is saved
	 * on its own, for Resume; the watched mark stays as it was. A null [position] (Watch live left
	 * before it reached live) saves nothing: Resume stays where the person was.
	 */
	fun reportStopped(lifecycleOwner: LifecycleOwner, item: BaseItemDto, streamInfo: StreamInfo, position: Long?, growing: Boolean) {
		val info = PlaybackStopInfo(
			itemId = item.id,
			positionTicks = position,
			mediaSourceId = streamInfo.mediaSourceId,
			liveStreamId = streamInfo.mediaSource?.liveStreamId,
			playSessionId = streamInfo.playSessionId,
			failed = growing,
		)

		lastStopReport = lifecycleOwner.lifecycleScope.launch(Dispatchers.IO + NonCancellable) {
			Timber.i("Reporting ${item.name} playback stopped at $position${if (growing) " (still recording)" else ""}")
			val itemApi = getApiClientForItem(item)
			runCatching {
				itemApi.playStateApi.reportPlaybackStopped(info)
			}.onFailure { error -> Timber.e(error, "Failed to report stopped playback!") }
			if (growing && position != null) runCatching {
				val ticks = growingStopPosition(position / 10_000L) * 10_000L
				itemApi.itemsApi.updateItemUserData(itemId = item.id, data = UpdateUserItemDataDto(playbackPositionTicks = ticks))
			}.onFailure { error -> Timber.w(error, "Failed to save the position of a recording still recording") }
		}

		// Update dataRefreshService
		dataRefreshService.lastPlayback = Instant.now()
		when (item.type) {
			BaseItemKind.MOVIE -> dataRefreshService.lastMoviePlayback = Instant.now()
			BaseItemKind.EPISODE -> dataRefreshService.lastTvPlayback = Instant.now()
			else -> Unit
		}
	}
}
