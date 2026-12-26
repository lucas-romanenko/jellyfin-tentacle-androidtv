package org.jellyfin.androidtv.ui.playback.overlay

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.data.repository.CatchUpRepository
import org.jellyfin.androidtv.ui.livetv.catchup.CatchUpModel
import org.jellyfin.androidtv.ui.navigation.Destination
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.java.KoinJavaComponent
import java.time.ZoneId

/**
 * "Start from beginning" while a channel plays live (server #867): offered when the channel can
 * replay and its programme began over a minute ago; it opens the programme's replay in the live
 * player's place.
 */
object ReplayStartOver {
	private val repository get() = KoinJavaComponent.get<CatchUpRepository>(CatchUpRepository::class.java)

	/** Epoch seconds of the programme on [channel] now: start to end, or null when unknown. */
	private fun programmeTimes(channel: BaseItemDto?): Pair<Long, Long>? {
		val program = channel?.currentProgram ?: return null
		val start = program.startDate ?: return null
		val end = program.endDate ?: return null
		val zone = ZoneId.systemDefault()
		return start.atZone(zone).toEpochSecond() to end.atZone(zone).toEpochSecond()
	}

	@JvmStatic
	fun canStartOver(channel: BaseItemDto?): Boolean {
		val times = programmeTimes(channel) ?: return false
		return CatchUpModel.canStartOver(repository.daysFor(channel?.id), times.first, times.second, System.currentTimeMillis() / 1000)
	}

	/**
	 * Runs [then] once it is known which channels can replay: at once when the guide already asked,
	 * else after asking (the player opened from Home's On Now, not the guide). Only if it changed.
	 */
	@JvmStatic
	fun whenKnown(owner: LifecycleOwner, then: Runnable) {
		val repository = repository
		if (repository.known) return
		owner.lifecycleScope.launch {
			if (repository.refreshChannels()) then.run()
		}
	}

	/** The replay of what [channel] shows now, from its start. */
	@JvmStatic
	fun destination(channel: BaseItemDto?): Destination.Fragment? {
		val times = programmeTimes(channel) ?: return null
		val id = channel?.id ?: return null
		return Destinations.replayPlayer(id.toString(), times.first, times.second, channel?.currentProgram?.name.orEmpty())
	}
}
