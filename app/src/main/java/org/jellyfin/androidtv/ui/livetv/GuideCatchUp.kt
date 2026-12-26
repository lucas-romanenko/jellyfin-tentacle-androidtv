package org.jellyfin.androidtv.ui.livetv

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.data.repository.CatchUpRepository
import org.jellyfin.androidtv.ui.GuideChannelHeader
import org.jellyfin.androidtv.ui.ProgramGridCell
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.livetv.catchup.ReplayList
import org.jellyfin.androidtv.ui.shared.menu.TvMenuAction
import org.jellyfin.androidtv.ui.shared.menu.TvMenus
import org.jellyfin.androidtv.util.Utils
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.android.ext.android.inject
import java.time.ZoneId
import java.util.UUID

/*
 * Replays in the guide (server #867): the mark on channels that can replay, Start from beginning /
 * Play from the start on programmes, and Replay earlier programmes on a channel.
 */

/**
 * Asks which channels can replay (one request with each channel load) and marks the rows already
 * on screen. No answer keeps the marks from the last one.
 */
fun LiveTvGuideFragment.loadCatchUpChannels() {
	val repository by inject<CatchUpRepository>()
	lifecycleScope.launch {
		if (repository.refreshChannels() && isAdded) refreshCatchUpMarks()
	}
}

/** OK on a programme that has begun: ask (Watch live / Start from beginning, …) instead of tuning. */
fun LiveTvGuideFragment.okShowsReplayChoices(): Boolean {
	val cell = mSelectedProgramView as? ProgramGridCell ?: return false
	val program = cell.program ?: mSelectedProgram ?: return false
	val userRepository by inject<UserRepository>()
	return guideOkAsks(guideChoicesFor(program, Utils.canManageRecordings(userRepository.currentUser.value)))
}

/** A replay of a guide programme from its start, full screen. */
fun LiveTvGuideFragment.openReplay(program: BaseItemDto) {
	val channelId = program.channelId ?: return
	val start = program.startDate ?: return
	val end = program.endDate ?: return
	val navigationRepository by inject<NavigationRepository>()
	val zone = ZoneId.systemDefault()
	navigationRepository.navigate(
		Destinations.replayPlayer(
			channel = channelId.toString(),
			start = start.atZone(zone).toEpochSecond(),
			end = end.atZone(zone).toEpochSecond(),
			title = program.name.orEmpty(),
		)
	)
}

/** "Replay earlier programmes": the list, and OK on one plays it. */
fun LiveTvGuideFragment.showReplayList(channelId: UUID, channelName: String?) {
	val navigationRepository by inject<NavigationRepository>()
	ReplayList.show(requireActivity(), channelId.toString(), channelName) { programme ->
		navigationRepository.navigate(
			Destinations.replayPlayer(channelId.toString(), programme.start, programme.end, programme.title)
		)
	}
}

fun LiveTvGuideFragment.channelNameOf(channelId: UUID): String? =
	liveChannels?.firstOrNull { it.id == channelId }?.name

/** What a long press (or Menu) on a channel's name offers. */
enum class GuideChannelChoice { REPLAY_EARLIER, ADD_FAVORITE, REMOVE_FAVORITE }

/**
 * A channel that can replay gets a menu (Replay earlier programmes, then its star); any other
 * channel keeps the direct star (null: [favoriteFromGuide] as before).
 */
fun guideChannelChoices(isFavorite: Boolean, catchUpDays: Int?): List<GuideChannelChoice>? =
	if (catchUpDays == null || catchUpDays <= 0) null
	else listOf(
		GuideChannelChoice.REPLAY_EARLIER,
		if (isFavorite) GuideChannelChoice.REMOVE_FAVORITE else GuideChannelChoice.ADD_FAVORITE,
	)

/** A long press or Menu on a channel's name. */
fun LiveTvGuideFragment.showChannelMenu() {
	val header = mSelectedProgramView as? GuideChannelHeader ?: return
	val channel = header.channel
	val repository by inject<CatchUpRepository>()
	val choices = guideChannelChoices(channel.userData?.isFavorite == true, repository.daysFor(channel.id))
	if (choices == null) {
		favoriteFromGuide()
		return
	}
	val context = requireContext()
	val actions = choices.map { choice ->
		when (choice) {
			GuideChannelChoice.REPLAY_EARLIER -> TvMenuAction(context.getString(R.string.replay_earlier)) {
				showReplayList(channel.id, channel.name)
			}
			GuideChannelChoice.ADD_FAVORITE -> TvMenuAction(context.getString(R.string.lbl_add_favorite)) {
				favoriteFromGuide()
			}
			GuideChannelChoice.REMOVE_FAVORITE -> TvMenuAction(context.getString(R.string.lbl_remove_favorite)) {
				favoriteFromGuide()
			}
		}
	}
	TvMenus.show(requireActivity(), listOfNotNull(channel.number, channel.name).joinToString("  "), actions)
}
