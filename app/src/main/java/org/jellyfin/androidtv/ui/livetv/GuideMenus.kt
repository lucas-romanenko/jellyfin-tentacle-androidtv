package org.jellyfin.androidtv.ui.livetv

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.cancelRecordingQuestion
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.data.model.DataRefreshService
import org.jellyfin.androidtv.data.repository.CatchUpRepository
import org.jellyfin.androidtv.data.repository.ItemMutationRepository
import org.jellyfin.androidtv.ui.GuideChannelHeader
import org.jellyfin.androidtv.ui.ProgramGridCell
import org.jellyfin.androidtv.ui.asTimerInfoDto
import org.jellyfin.androidtv.ui.copyWithSeriesTimerId
import org.jellyfin.androidtv.ui.copyWithTimerId
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.rethrowIfCancelled
import org.jellyfin.androidtv.ui.shared.menu.TvMenuAction
import org.jellyfin.androidtv.ui.shared.menu.TvMenus
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.androidtv.util.Utils
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.android.ext.android.inject
import timber.log.Timber
import java.time.Instant
import java.time.LocalDateTime

/** A choice of a guide programme's menu, in the order shown. */
enum class GuideProgrammeChoice {
	/** On now: play the channel. */
	WATCH_NOW,

	/** On now on a channel that can replay, begun over a minute ago: a replay from its start. */
	START_OVER,

	/** Over, on a channel that can replay, still in what it keeps: a replay from its start. */
	PLAY_FROM_START,

	/** Not on now (later, or over): play what the channel shows now. */
	TUNE_TO_CHANNEL,
	RECORD,
	CANCEL_RECORDING,
	RECORD_SERIES,
	CANCEL_SERIES,

	/** A channel that can replay: the list of what it aired. */
	REPLAY_EARLIER,
	DETAILS,
}

/**
 * A guide programme's menu (a long press of OK, the Menu key, or OK on a programme that hasn't
 * started): Watch now or Tune to channel, Record this / Record every episode (their cancels when
 * already booked) for people who may manage recordings while it hasn't ended, then Details. No
 * Favorite: a star here read as starring the show, and it starred the channel (Lucas, 24 Oct); a
 * channel is starred on its name in the left column.
 *
 * On a channel that can replay ([catchUpDays], server #867): Start from beginning after Watch live
 * on what's on now (once it has run a minute), Play from the start first on what has ended (while
 * the channel still keeps it), and Replay earlier programmes before Details.
 */
fun guideProgrammeChoices(
	start: LocalDateTime?,
	end: LocalDateTime?,
	now: LocalDateTime,
	canManage: Boolean,
	timerId: String?,
	seriesTimerId: String?,
	isSeries: Boolean,
	catchUpDays: Int? = null,
	hasProgramme: Boolean = true,
): List<GuideProgrammeChoice> = buildList {
	val onNow = start != null && end != null && !start.isAfter(now) && end.isAfter(now)
	val ended = end != null && !end.isAfter(now)
	val replays = catchUpDays != null && catchUpDays > 0
	if (onNow) {
		add(GuideProgrammeChoice.WATCH_NOW)
		if (replays && java.time.Duration.between(start!!, now).seconds > 60) add(GuideProgrammeChoice.START_OVER)
	} else {
		if (replays && ended && end!!.isAfter(now.minusDays(catchUpDays!!.toLong()))) add(GuideProgrammeChoice.PLAY_FROM_START)
		add(GuideProgrammeChoice.TUNE_TO_CHANNEL)
	}
	// A "No program data" cell has no programme behind it: nothing to record, no page to open
	if (!hasProgramme) return@buildList
	if (canManage && !ended) {
		add(if (timerId != null) GuideProgrammeChoice.CANCEL_RECORDING else GuideProgrammeChoice.RECORD)
		if (isSeries || seriesTimerId != null) {
			add(if (seriesTimerId != null) GuideProgrammeChoice.CANCEL_SERIES else GuideProgrammeChoice.RECORD_SERIES)
		}
	}
	if (replays) add(GuideProgrammeChoice.REPLAY_EARLIER)
	add(GuideProgrammeChoice.DETAILS)
}

/**
 * Whether OK on a programme that has begun asks first instead of tuning at once: when there is a
 * replay to offer (Start from beginning on what's on now, Play from the start on what has ended).
 * Elsewhere OK tunes the channel straight away, as before.
 */
fun guideOkAsks(choices: List<GuideProgrammeChoice>): Boolean =
	GuideProgrammeChoice.START_OVER in choices || GuideProgrammeChoice.PLAY_FROM_START in choices

/**
 * Whether a programme can have Record every episode. Jellyfin marks series only when the guide
 * data says so, and Tentacle's guide says nothing (no programme was a series or a movie on the Sony,
 * 25 Oct), so it would never show. A series timer without a series id records every airing of the
 * same name on that channel (checked on production), so it is offered for everything but films.
 */
fun guideProgrammeHasEpisodes(isSeries: Boolean?, isMovie: Boolean?): Boolean = isSeries == true || isMovie != true

/** The focused programme's menu ([guideProgrammeChoices]), in the app's one menu style. */
fun LiveTvGuideFragment.showProgramMenu() {
	val cell = mSelectedProgramView as? ProgramGridCell ?: return
	// The cell holds the programme as last changed (Record / Cancel, the live timer marks), while
	// mSelectedProgram may still be the copy from when the guide loaded.
	val program = cell.program ?: mSelectedProgram ?: return
	mSelectedProgram = program
	val channelId = program.channelId ?: return

	val userRepository by inject<UserRepository>()
	val playbackHelper by inject<PlaybackHelper>()
	val navigationRepository by inject<NavigationRepository>()
	val context = requireContext()

	val choices = guideChoicesFor(program, Utils.canManageRecordings(userRepository.currentUser.value))
	val replays = GuideProgrammeChoice.REPLAY_EARLIER in choices
	val actions = choices.map { choice ->
		when (choice) {
			// "Watch live" next to the replays, so the two read as a pair
			GuideProgrammeChoice.WATCH_NOW -> TvMenuAction(context.getString(if (replays) R.string.replay_watch_live else R.string.lbl_watch_now)) {
				playbackHelper.retrieveAndPlay(channelId, false, context)
			}
			GuideProgrammeChoice.START_OVER -> TvMenuAction(context.getString(R.string.replay_start_over)) {
				openReplay(program)
			}
			GuideProgrammeChoice.PLAY_FROM_START -> TvMenuAction(context.getString(R.string.replay_play_from_start)) {
				openReplay(program)
			}
			GuideProgrammeChoice.REPLAY_EARLIER -> TvMenuAction(context.getString(R.string.replay_earlier)) {
				showReplayList(channelId, channelNameOf(channelId))
			}
			GuideProgrammeChoice.TUNE_TO_CHANNEL -> TvMenuAction(context.getString(R.string.lbl_tune_to_channel)) {
				playbackHelper.retrieveAndPlay(channelId, false, context)
			}
			GuideProgrammeChoice.RECORD -> TvMenuAction(context.getString(R.string.lbl_record_this)) {
				recordFromGuide(cell, program, series = false)
			}
			GuideProgrammeChoice.RECORD_SERIES -> TvMenuAction(context.getString(R.string.lbl_record_every_episode)) {
				recordFromGuide(cell, program, series = true)
			}
			GuideProgrammeChoice.CANCEL_RECORDING -> TvMenuAction(context.getString(R.string.lbl_cancel_this_recording)) {
				confirmCancelFromGuide(cell, program)
			}
			GuideProgrammeChoice.CANCEL_SERIES -> TvMenuAction(
				label = context.getString(R.string.lbl_cancel_series_ellipsis),
				hint = context.getString(R.string.hint_cancel_series),
			) { confirmCancelSeriesFromGuide(cell, program) }
			GuideProgrammeChoice.DETAILS -> TvMenuAction(context.getString(R.string.lbl_details)) {
				navigationRepository.navigate(Destinations.channelDetails(program.id, channelId, program))
			}
		}
	}
	TvMenus.show(requireActivity(), guideMenuTitle(program), actions)
}

/** [guideProgrammeChoices] for a guide programme as it is now. */
fun LiveTvGuideFragment.guideChoicesFor(program: BaseItemDto, canManage: Boolean): List<GuideProgrammeChoice> {
	val catchUp by inject<CatchUpRepository>()
	// The "No program data" cells are folders
	val hasProgramme = program.type != org.jellyfin.sdk.model.api.BaseItemKind.FOLDER
	return guideProgrammeChoices(
		start = program.startDate,
		end = program.endDate,
		now = LocalDateTime.now(),
		canManage = canManage,
		timerId = program.timerId,
		seriesTimerId = program.seriesTimerId,
		isSeries = guideProgrammeHasEpisodes(program.isSeries, program.isMovie),
		catchUpDays = if (hasProgramme) catchUp.daysFor(program.channelId) else null,
		hasProgramme = hasProgramme,
	)
}

/** "Hockey Night · 7:00 PM": the programme and when, so the menu says what it is about. */
private fun LiveTvGuideFragment.guideMenuTitle(program: BaseItemDto): String {
	val start = program.startDate ?: return program.name.orEmpty()
	val time = android.text.format.DateFormat.getTimeFormat(requireContext())
		.format(java.util.Date.from(start.atZone(java.time.ZoneId.systemDefault()).toInstant()))
	return listOfNotNull(program.name, time).joinToString(" · ")
}

private fun LiveTvGuideFragment.showGuideRequestFailure(error: Throwable, @StringRes message: Int) {
	// The guide closed while this ran: there is nothing to tell
	error.rethrowIfCancelled()
	Timber.e(error, "Live TV recording request failed")
	context?.let { Toast.makeText(it, it.getString(message), Toast.LENGTH_LONG).show() }
}

/** The cell (and the header above the grid) show [program] as it is now. */
private fun LiveTvGuideFragment.showProgramChanged(cell: ProgramGridCell, program: BaseItemDto) {
	cell.setProgram(program)
	cell.setRecSeriesTimer(program.seriesTimerId)
	cell.setRecTimer(program.timerId)
	if (mSelectedProgramView === cell) mSelectedProgram = program
}

private fun LiveTvGuideFragment.recordFromGuide(cell: ProgramGridCell, program: BaseItemDto, series: Boolean) {
	val api by inject<ApiClient>()
	lifecycleScope.launch {
		runCatching {
			withContext(Dispatchers.IO) {
				val defaults by api.liveTvApi.getDefaultTimer(program.id.toString())
				if (series) api.liveTvApi.createSeriesTimer(defaults)
				else api.liveTvApi.createTimer(defaults.asTimerInfoDto())
				api.liveTvApi.getProgram(program.id.toString()).content
			}
		}.onSuccess { updated ->
			showProgramChanged(cell, updated)
			context?.let { Toast.makeText(it, R.string.msg_set_to_record, Toast.LENGTH_SHORT).show() }
		}.onFailure { error ->
			showGuideRequestFailure(error, R.string.msg_unable_to_create_recording)
		}
	}
}

private fun LiveTvGuideFragment.confirmCancelFromGuide(cell: ProgramGridCell, program: BaseItemDto) {
	val timerId = program.timerId ?: return
	TvMenus.confirm(
		activity = requireActivity(),
		message = getString(cancelRecordingQuestion(program.startDate, LocalDateTime.now())),
		confirmLabel = getString(R.string.lbl_cancel_recording),
		cancelLabel = getString(R.string.lbl_keep_it),
	) {
		val api by inject<ApiClient>()
		lifecycleScope.launch {
			runCatching {
				withContext(Dispatchers.IO) { api.liveTvApi.cancelTimer(timerId) }
			}.onSuccess {
				showProgramChanged(cell, program.copyWithTimerId(null))
				context?.let { Toast.makeText(it, R.string.msg_recording_cancelled, Toast.LENGTH_SHORT).show() }
			}.onFailure { error ->
				showGuideRequestFailure(error, R.string.msg_unable_to_cancel)
			}
		}
	}
}

private fun LiveTvGuideFragment.confirmCancelSeriesFromGuide(cell: ProgramGridCell, program: BaseItemDto) {
	val seriesTimerId = program.seriesTimerId ?: return
	TvMenus.confirm(
		activity = requireActivity(),
		message = getString(R.string.msg_cancel_entire_series),
		confirmLabel = getString(R.string.lbl_cancel_series),
		cancelLabel = getString(R.string.lbl_keep_it),
	) {
		val api by inject<ApiClient>()
		lifecycleScope.launch {
			runCatching {
				withContext(Dispatchers.IO) { api.liveTvApi.cancelSeriesTimer(seriesTimerId) }
			}.onSuccess {
				showProgramChanged(cell, program.copyWithSeriesTimerId(null))
				context?.let { Toast.makeText(it, R.string.msg_recording_cancelled, Toast.LENGTH_SHORT).show() }
			}.onFailure { error ->
				showGuideRequestFailure(error, R.string.msg_unable_to_cancel)
			}
		}
	}
}

/** What a long press on a channel's name does: star it at once, or ask before taking the star off. */
enum class GuideFavoriteStep { ADD, CONFIRM_REMOVE }

fun guideFavoriteStep(isFavorite: Boolean): GuideFavoriteStep =
	if (isFavorite) GuideFavoriteStep.CONFIRM_REMOVE else GuideFavoriteStep.ADD

/**
 * A long press of OK on a channel's name (left column): not a favourite yet → starred now, with a
 * small "Added to Favorites"; a favourite → "Remove <channel> from your Favorites?" first (Lucas,
 * 24 Oct: one held press took the star off before).
 */
fun LiveTvGuideFragment.favoriteFromGuide() {
	val header = mSelectedProgramView as? GuideChannelHeader ?: return
	val channel = header.channel
	when (guideFavoriteStep(channel.userData?.isFavorite == true)) {
		GuideFavoriteStep.ADD -> setChannelFavorite(header, true)
		GuideFavoriteStep.CONFIRM_REMOVE -> TvMenus.confirm(
			activity = requireActivity(),
			message = getString(R.string.msg_remove_channel_favorite, channel.name.orEmpty()),
			confirmLabel = getString(R.string.lbl_remove),
			cancelLabel = getString(R.string.lbl_cancel),
		) { setChannelFavorite(header, false) }
	}
}

private fun LiveTvGuideFragment.setChannelFavorite(header: GuideChannelHeader, favorite: Boolean) {
	val itemMutationRepository by inject<ItemMutationRepository>()
	val dataRefreshService by inject<DataRefreshService>()

	lifecycleScope.launch {
		runCatching {
			itemMutationRepository.setFavorite(item = header.channel.id, favorite = favorite)
		}.onSuccess { userData ->
			val updated = header.channel.copy(userData = userData)
			header.channel = updated
			header.findViewById<android.view.View>(R.id.favImage).isVisible = userData.isFavorite
			// The stored copy too: the Favorites count and view read it
			TvManager.updateChannel(updated)
			onFavoritesChanged()
			dataRefreshService.lastFavoriteUpdate = Instant.now()
			context?.let {
				Toast.makeText(
					it,
					if (userData.isFavorite) R.string.msg_added_to_favorites else R.string.msg_removed_from_favorites,
					Toast.LENGTH_SHORT,
				).show()
			}
		}.onFailure { error ->
			error.rethrowIfCancelled()
			Timber.e(error, "Unable to change the channel's favourite")
			context?.let { Toast.makeText(it, R.string.msg_unable_to_update, Toast.LENGTH_LONG).show() }
		}
	}
}
