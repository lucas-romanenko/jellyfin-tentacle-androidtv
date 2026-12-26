@file:JvmName("TentacleSubtitlesPlayer")

package org.jellyfin.androidtv.ui.playback

import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.repository.SubtitleFetchResult
import org.jellyfin.androidtv.data.repository.TentacleRepository
import org.jellyfin.androidtv.ui.playback.segment.youtubeVideoId
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.koin.java.KoinJavaComponent
import timber.log.Timber
import java.util.UUID

/**
 * What the player knows about the subtitles Tentacle gets ready for the playing title (#251),
 * kept across a reopen of the same title. Decisions: TentacleSubtitles.kt.
 */
class TentacleSubtitleWatch {
	var itemId: UUID? = null
	var prefs: SubtitlePrefs? = null
	var status: SubtitleStatus? = null

	/** Tracks Tentacle added since the title opened that the player hasn't loaded yet. */
	var arrived: List<SubTrack> = emptyList()

	/** Languages the person picked in the menu while they were getting ready. */
	val asked = mutableSetOf<String>()

	/** The person picked None in this play: nothing turns on by itself any more. */
	var turnedOff = false
	var announced = false
	/** Languages a Get / Get another is running for. */
	val fetching = mutableSetOf<String>()

	/** The language a reopen for a new subtitle is waiting or under way for: never a second one. */
	var reopeningLanguage: String? = null
	var reopeningAt = 0L

	/** A reopen is under way (one that never got going is forgotten after 30 s). */
	val reopening: Boolean
		get() = reopeningLanguage != null && android.os.SystemClock.elapsedRealtime() - reopeningAt < 30_000

	fun reopened() {
		reopeningLanguage = null
	}

	/** The last status that answered said Tentacle was working on the title. */
	var lastWorking = false

	/** Bumped by the person's own pick: a reopen waiting for play (or a fetch's answer) then stands down. */
	var choice = 0
	var job: Job? = null

	/** A reopen waiting for play, on its own: the status watch can end and start again meanwhile. */
	var reopenJob: Job? = null

	fun reset(id: UUID?) {
		job?.cancel()
		job = null
		reopenJob?.cancel()
		reopenJob = null
		itemId = id
		prefs = null
		status = null
		arrived = emptyList()
		asked.clear()
		turnedOff = false
		announced = false
		fetching.clear()
		reopeningLanguage = null
		lastWorking = false
	}
}

private fun tentacle(): TentacleRepository = KoinJavaComponent.get(TentacleRepository::class.java)

private fun MediaStream.toSubTrack() = SubTrack(index, language, isForced, isExternal, path)

/** [subtitleIndexFor] in a PlaybackInfo answer's source (PlaybackController.playInternal). */
fun subtitleIndexIn(source: MediaSourceInfo?, requested: Int, language: String, path: String?): Int? =
	subtitleIndexFor(subTracks(source), requested, language, path)

/** The arrived list with [track] in place of any earlier entry in its language. */
private fun withArrived(arrived: List<SubTrack>, track: SubTrack): List<SubTrack> =
	arrived.filterNot { sameLanguage(it.language, track.language) } + track

/** A full subtitle of the open source is on (a forced one Jellyfin picked by itself doesn't count). */
private fun PlaybackController.fullSubtitleShowing(): Boolean =
	subTracks(currentMediaSource).any { it.index == subtitleStreamIndex && !it.forced }

private fun subTracks(source: MediaSourceInfo?): List<SubTrack> =
	source?.mediaStreams.orEmpty().filter { it.type == MediaStreamType.SUBTITLE }.map { it.toSubTrack() }

/** A film or episode Tentacle could get subtitles ready for: not live, not still recording, this server. */
private fun PlaybackController.videoTitle(item: BaseItemDto?): Boolean =
	item != null && !isLiveTv && !isGrowingRecording && mCurrentOptions?.serverId == null && item.type != BaseItemKind.TV_CHANNEL &&
		item.type != BaseItemKind.AUDIO && youtubeVideoId(item.providerIds) == null

/**
 * Whether the CC button shows for Tentacle's sake: on a Tentacle title, even with no tracks yet.
 * Shown once Tentacle's subtitle choice was read for the title, so its menu always has Tentacle's
 * entries (also when the app opened straight onto the title, before Home asked the plugin).
 */
fun PlaybackController.offersTentacleSubtitles(): Boolean {
	val item = currentlyPlayingItem
	if (!videoTitle(item)) return false
	// Once Tentacle's choice was read for this title (the button is laid out again then)
	return tentacleSubs.itemId == item?.id && tentacleSubs.prefs != null && tentacleSubs.status?.unsupported != true
}

/** The source's own tracks plus the ones Tentacle added since it opened. */
fun PlaybackController.tentacleSubTracks(): List<SubTrack> =
	subTracks(currentMediaSource) + tentacleSubs.arrived

private fun PlaybackController.audioLanguage(): String? {
	val source = currentMediaSource ?: return null
	val audio = source.mediaStreams.orEmpty().filter { it.type == MediaStreamType.AUDIO }
	val index = runCatching { audioStreamIndex }.getOrDefault(-1).takeIf { it >= 0 } ?: source.defaultAudioStreamIndex
	return (audio.firstOrNull { it.index == index } ?: audio.firstOrNull())?.language
}

private fun PlaybackController.toast(text: String) {
	val context = fragment?.context ?: return
	Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}

/** The menu's Tentacle entries for the source playing now. */
fun PlaybackController.tentacleSubtitleExtras(): List<SubtitleExtra> {
	val watch = tentacleSubs
	if (!offersTentacleSubtitles() || watch.itemId != currentlyPlayingItem?.id) return emptyList()
	val tracks = tentacleSubTracks()
	val selected = subTracks(currentMediaSource).firstOrNull { it.index == subtitleStreamIndex }
	return subtitleExtras(watch.prefs, watch.status, tracks, selected, watch.arrived.mapNotNull { it.language }.toSet())
}

/** The menu's words for [extra]. */
fun PlaybackController.tentacleExtraLabel(extra: SubtitleExtra): String {
	val context = fragment?.context ?: return ""
	val name = tentacleSubs.prefs?.name(extra.language) ?: extra.language
	return when (extra) {
		is SubtitleExtra.Getting -> when {
			extra.percent != null -> context.getString(R.string.tentacle_subs_getting_percent, name, extra.percent)
			else -> context.getString(R.string.tentacle_subs_getting, name)
		}
		is SubtitleExtra.Get -> context.getString(R.string.tentacle_subs_get, name)
		is SubtitleExtra.Another -> context.getString(R.string.tentacle_subs_another)
	}
}

/** A track of the open source (or None, -1) picked in the CC menu. */
fun PlaybackController.pickSubtitle(index: Int) {
	tentacleSubs.choice++
	tentacleSubs.asked.clear()  // their pick now, not what they asked for while it got ready
	tentacleSubs.turnedOff = index == -1
	setSubtitleIndex(index)
}

/** A subtitle Tentacle added since the title opened, picked in the CC menu: reopen with it. */
fun PlaybackController.pickArrived(track: SubTrack) {
	val watch = tentacleSubs
	watch.choice++  // their pick wins over a reopen waiting for play
	watch.turnedOff = false
	val language = track.language ?: return
	if (watch.reopening) return toast(fragment?.context?.getString(R.string.tentacle_subs_still_opening) ?: return)
	if (reopenWithSubtitle(track.index, language, track.path, true)) {
		watch.reopeningLanguage = language
		watch.reopeningAt = android.os.SystemClock.elapsedRealtime()
	}
}

/** One of Tentacle's entries picked in the CC menu. */
fun PlaybackController.pickTentacleExtra(extra: SubtitleExtra) {
	val context = fragment?.context ?: return
	val name = tentacleSubs.prefs?.name(extra.language) ?: extra.language
	when (extra) {
		is SubtitleExtra.Getting -> {
			val watch = tentacleSubs
			watch.asked += extra.language
			watch.turnedOff = false
			toast(context.getString(R.string.tentacle_subs_turn_on_when_ready, name))
			val id = currentlyPlayingItem?.id
			val prefs = watch.prefs
			if (id != null && prefs != null && watch.job?.isActive != true) watch.job = fragment?.lifecycleScope?.launch { follow(id, prefs) }
		}
		is SubtitleExtra.Get -> fetchTentacleSubtitle(extra.language, another = false)
		is SubtitleExtra.Another -> fetchTentacleSubtitle(extra.language, another = true)
	}
}

private fun PlaybackController.fetchTentacleSubtitle(language: String, another: Boolean) {
	val context = fragment?.context ?: return
	val watch = tentacleSubs
	val id = currentlyPlayingItem?.id ?: return
	val name = watch.prefs?.name(language) ?: language
	val key = languageKey(language) ?: language
	if (key in watch.fetching) return toast(context.getString(R.string.tentacle_subs_still_looking, name))
	watch.fetching += key
	toast(context.getString(if (another) R.string.tentacle_subs_looking_another else R.string.tentacle_subs_looking, name))
	val showingIndex = subtitleStreamIndex
	val choice = watch.choice
	val showingPath = currentMediaSource?.mediaStreams?.firstOrNull { it.type == MediaStreamType.SUBTITLE && it.index == showingIndex }?.path
	// The files beside the title in that language before the fetch: the new one is none of them
	val pathsBefore = currentMediaSource?.mediaStreams.orEmpty()
		.filter { it.type == MediaStreamType.SUBTITLE && it.isExternal && sameLanguage(it.language, language) }
		.mapNotNull { it.path }.toSet()
	fragment.lifecycleScope.launch {
		val result = tentacle().getAnotherSubtitle(id, language)
		if (watch.itemId != id) return@launch
		watch.fetching -= key
		when (result) {
			SubtitleFetchResult.FOUND -> {
				// Jellyfin is looking at the title again: its file beside the title in that language
				// (after a moment for Another, whose file may only be replaced in place)
				val track = findTrack(id) { attempt, after ->
					val inLanguage = after.filter { !it.isForced && sameLanguage(it.language, language) }
					if (another) {
						// A file other than the one showing at once; the one showing (Tentacle replaced
						// its own file in place) only after Jellyfin had time to list a new name
						val external = inLanguage.filter { it.isExternal }
						(external.firstOrNull { it.path != null && it.path !in pathsBefore }
							?: (external.firstOrNull { showingPath != null && it.path == showingPath } ?: external.firstOrNull())
								.takeIf { attempt >= 2 })?.toSubTrack()
					} else {
						(inLanguage.firstOrNull { it.isExternal } ?: inLanguage.firstOrNull())?.toSubTrack()
					}
				}
				if (watch.itemId != id || currentlyPlayingItem?.id != id) return@launch
				if (track == null) return@launch toast(context.getString(R.string.tentacle_subs_in_reopen, name))
				watch.turnedOff = false
				toast(context.getString(R.string.tentacle_subs_in, name))
				val loaded = subTracks(currentMediaSource).firstOrNull { !it.forced && sameLanguage(it.language, language) }
				if (!another && loaded != null) {
					// Already open (the status reads found it first): just show it
					if (watch.choice == choice) setSubtitleIndex(loaded.index)
				} else if (!another && watch.reopening && sameLanguage(watch.reopeningLanguage, language)) {
					// The status reads found it first and are reopening with it
				} else if (watch.reopening || watch.choice != choice) {
					// Reopening for another language, or the person picked something meanwhile:
					// listed now (also another file in the language showing), picked from the menu
					watch.arrived = withArrived(watch.arrived, track)
				} else {
					if (!another) watch.arrived = withArrived(watch.arrived, track)
					// Another may have replaced the file showing in place: reopen to load it
					Timber.i("Tentacle subtitles: %s in (track %d here, was showing %d), reopening", language, track.index, showingIndex)
					// Not over a pick the person made meanwhile (None, another track)
					reopenWhenPlaying(id, track, replace = another) { true }
				}
			}
			SubtitleFetchResult.NONE_FOUND -> toast(
				context.getString(if (another) R.string.tentacle_subs_none_other else R.string.tentacle_subs_none, name),
			)
			SubtitleFetchResult.FAILED -> {
				toast(context.getString(R.string.tentacle_subs_failed))
				// The answer may have been cut off (a proxy's timeout) while Tentacle carries on:
				// keep looking for it, and turn it on when it comes
				if (!another) {
					watch.asked += language
					val prefs = watch.prefs
					if (prefs != null && watch.job?.isActive != true) watch.job = fragment?.lifecycleScope?.launch { follow(id, prefs) }
				}
			}
		}
	}
}

/**
 * Reopen with [track] (by its language; the index is a hint) once the title plays: never starts a title the person paused
 * (they may have left the room), nor while it is still starting. [replace]: reopen even when that
 * language is showing (Get another replaced its file). [still]: whether it is still wanted after the wait.
 */
private suspend fun PlaybackController.reopenWhenPlaying(
	id: UUID,
	track: SubTrack,
	replace: Boolean = false,
	userPicked: Boolean = true,
	still: () -> Boolean,
) {
	val language = track.language ?: return
	val watch = tentacleSubs
	val choice = watch.choice
	// Only once it really plays: not paused, and not while it is still starting or retrying
	while (!isPlaying && currentlyPlayingItem?.id == id && watch.choice == choice) delay(1_000)
	if (currentlyPlayingItem?.id != id || watch.itemId != id || watch.choice != choice || !still()) return
	if (watch.reopening) return
	// Another reopen already put it on (only Get another reopens a language that is showing)
	if (!replace && subTracks(currentMediaSource).any { it.index == subtitleStreamIndex && sameLanguage(it.language, language) }) return
	watch.reopeningLanguage = language
	watch.reopeningAt = android.os.SystemClock.elapsedRealtime()
	if (!reopenWithSubtitle(track.index, language, track.path, userPicked)) watch.reopened()
	// otherwise cleared when the reopened stream starts (onTentacleSubtitlesStart), or after 30 s
}

/**
 * The title's subtitle tracks as the server lists them now, until [pick] (given the attempt) finds
 * one: Tentacle has asked Jellyfin to look at the title again, which takes a moment. Null after ~15 s.
 */
private suspend fun PlaybackController.findTrack(
	id: UUID,
	pick: (attempt: Int, after: List<MediaStream>) -> SubTrack?,
): SubTrack? {
	val api = KoinJavaComponent.get<ApiClient>(ApiClient::class.java)
	repeat(6) { attempt ->
		if (attempt > 0) delay(2_500)
		if (currentlyPlayingItem?.id != id) return null
		val sourceId = currentMediaSource?.id
		val fresh = runCatching {
			withContext(Dispatchers.IO) { api.userLibraryApi.getItem(itemId = id).content }
		}.onFailure { Timber.d(it, "Tentacle subtitles: title not read again") }.getOrNull() ?: return@repeat
		val source = fresh.mediaSources?.firstOrNull { it.id == sourceId } ?: fresh.mediaSources?.firstOrNull()
		val after = source?.mediaStreams.orEmpty().filter { it.type == MediaStreamType.SUBTITLE }
		pick(attempt, after)?.let { return it }
	}
	return null
}

/**
 * The player opened [item] (called on every open, a reopen of the same title included): follow
 * what Tentacle gets ready for it while it plays.
 */
fun PlaybackController.onTentacleSubtitlesStart(item: BaseItemDto?) {
	val watch = tentacleSubs
	if (!videoTitle(item)) return watch.reset(null)
	if (watch.itemId == item!!.id) {
		// Reopened: a language it loaded now is no longer "arrived"
		watch.reopened()
		val loaded = subTracks(currentMediaSource).filter { !it.forced }
		watch.arrived = watch.arrived.filter { a -> loaded.none { sameLanguage(it.language, a.language) } }
		return
	}
	watch.reset(item.id)
	val id = item.id
	watch.job = fragment?.lifecycleScope?.launch {
		val repo = tentacle()
		// Asked once per server and kept; also when the app opened straight onto this title
		if (!repo.checkAvailable()) return@launch
		// A slow answer (3 s) isn't the end: three tries
		var prefs: SubtitlePrefs? = null
		for (attempt in 0 until 3) {
			prefs = repo.getSubtitlePrefs()
			if (prefs != null || watch.itemId != id) break
			delay(3_000)
		}
		if (prefs == null || watch.itemId != id) return@launch
		watch.prefs = prefs
		if (watch.itemId == id) fragment?.leanbackOverlayFragment?.playerGlue?.showSubtitleAction()
		follow(id, prefs)
	}
}

/** Read Tentacle's status for the title while one of the person's languages is missing. */
private suspend fun PlaybackController.follow(id: UUID, prefs: SubtitlePrefs) {
	val watch = tentacleSubs
	val repo = tentacle()
	var reads = 0
	var unlisted = 0
	var unanswered = 0
	while (watch.itemId == id) {
		val wanted = missingLanguages(prefs, tentacleSubTracks())
		if (wanted.isEmpty()) break
		val status = repo.getSubtitleStatus(id)
		if (watch.itemId != id) break
		watch.status = status ?: watch.status
		if (status != null) {
			watch.lastWorking = status.working
			unanswered = 0
		}
		// Only once Tentacle is actually on it: nothing queued may mean nothing comes
		if (!watch.announced && status?.working == true) {
			watch.announced = true
			expectsSubtitleAtStart(prefs, wanted, audioLanguage(), showing = fullSubtitleShowing())?.let { lang ->
				toast(fragment?.context?.getString(R.string.tentacle_subs_getting_ready_note, prefs.name(lang)) ?: return@let)
			}
		}
		val ready = wanted.filter { lang -> status?.languages?.any { sameLanguage(it, lang) } == true }
		// Tentacle has the file but Jellyfin doesn't list it yet: look again for a while
		if (ready.isNotEmpty()) {
			if (arrive(id, prefs, ready)) continue  // the next ready language, if any
			if (++unlisted > 6) break
			delay(5_000)
			continue
		}
		// Someone picked "getting ready": keep looking (every 15 s, 10 min) after the usual reads end
		// One unanswered read while Tentacle works (a timeout, a restart) doesn't end the watch
		val wait = (if (status == null && watch.lastWorking && ++unanswered <= 5) 8_000L else nextStatusReadMs(status, reads++))
			?: if (watch.asked.isNotEmpty() && reads < 60) 15_000L else break
		delay(wait)
	}
	// No longer followed: the menu offers Get instead of "getting ready" forever
	if (watch.itemId == id && watch.status?.working == true) watch.status = null
}

/**
 * Tentacle has [ready] languages for the title: list them, and turn one on if the person wants it.
 * False when Jellyfin doesn't list any of them yet.
 */
private suspend fun PlaybackController.arrive(id: UUID, prefs: SubtitlePrefs, ready: List<String>): Boolean {
	val watch = tentacleSubs
	val track = findTrack(id) { _, after ->
		arrivedTrack(ready, subTracks(currentMediaSource), after.map { it.toSubTrack() })
	} ?: return false
	if (watch.itemId != id || currentlyPlayingItem?.id != id) return true
	watch.arrived = withArrived(watch.arrived, track)
	val language = track.language ?: return true
	fun wanted() = turnsOnByItself(prefs, language, audioLanguage(), watch.asked, showing = fullSubtitleShowing(), turnedOff = watch.turnedOff)
	Timber.i("Tentacle subtitles: %s ready (track %d in the item), turning on: %s", language, track.index, wanted())
	// In its own coroutine: the watch keeps reading the status meanwhile (it may wait for unpause)
	if (wanted()) {
		watch.reopenJob?.cancel()
		watch.reopenJob = fragment?.lifecycleScope?.launch {
			reopenWhenPlaying(id, track, userPicked = watch.asked.any { sameLanguage(it, language) }) { wanted() }
		}
	}
	return true
}
