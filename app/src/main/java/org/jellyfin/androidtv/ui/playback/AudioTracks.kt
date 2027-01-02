@file:JvmName("AudioTracks")

package org.jellyfin.androidtv.ui.playback

import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType

/*
 * Which audio track a number means.
 *
 * Jellyfin numbers a title's tracks with the files beside it first. A subtitle that arrives next to
 * the file (Tentacle's, Bazarr's, a download) therefore moves every other number up: the list the
 * queue got when Play was pressed and the server's answer an episode later number the same sound
 * differently. And Tentacle cuts the answer's subtitles to the person's languages and lists them
 * last, so the outside files can't be counted off the top of the list. What stays is a track's
 * place among the file's own audio tracks: numbers are matched by that.
 */

private fun List<MediaStream>?.audio(): List<MediaStream> =
	orEmpty().filter { it.type == MediaStreamType.AUDIO }.sortedBy { it.index }

/** The audio tracks inside the file, in the file's order. */
private fun List<MediaStream>?.ownAudio(): List<MediaStream> = audio().filterNot { it.isExternal }

/** The number of the file's first track (its video or sound: those are never cut from the list). */
private fun List<MediaStream>?.firstOwnIndex(): Int = orEmpty().filterNot { it.isExternal }.minOfOrNull { it.index } ?: 0

/** The track list of a title's version [id], null when it isn't among [sources]. */
fun streamsOfVersion(sources: List<MediaSourceInfo>?, id: String?): List<MediaStream>? =
	sources.orEmpty().firstOrNull { id != null && it.id == id }?.mediaStreams

/** The audio track [streams] numbers [index], null when that is no audio track. */
fun audioTrack(streams: List<MediaStream>?, index: Int): MediaStream? = streams.audio().firstOrNull { it.index == index }

/**
 * The number in the id of a Media3 track group: its place in the file ("1", or "0:1" when outside
 * subtitles play along). Null for an HLS rendition, which has a name instead.
 */
fun playerTrackNumber(groupId: String): Int? =
	groupId.split(":").let { if (it.size > 1) it[1] else it[0] }.toIntOrNull()

/**
 * The player's number for the audio track that [streams] numbers [index], out of the [numbers] of
 * all audio tracks the player found. Null when the player doesn't have it.
 */
fun playerAudioNumber(streams: List<MediaStream>?, index: Int, numbers: Collection<Int>): Int? {
	val own = streams.ownAudio()
	val place = own.indexOfFirst { it.index == index }
	if (place < 0) return null
	// As many as Jellyfin lists: the same place. Otherwise the player doesn't read one of them
	// (a codec it doesn't know in a recording): counted from the file's first track
	val number = if (own.size == numbers.size) numbers.sorted()[place] else index - streams.firstOwnIndex()
	return number.takeIf { it in numbers }
}

/** The other way: what [streams] numbers the player's audio track [number], null when it can't be told. */
fun jellyfinAudioIndex(streams: List<MediaStream>?, number: Int, numbers: Collection<Int>): Int? {
	val own = streams.ownAudio()
	if (own.size == numbers.size) return own.getOrNull(numbers.sorted().indexOf(number))?.index
	return own.firstOrNull { it.index == number + streams.firstOwnIndex() }?.index
}

/**
 * The number [now] (the server's answer) gives the audio track that [before] numbered [asked].
 * Null when the answer has no such track: the server's own choice plays then.
 */
fun audioIndexIn(now: List<MediaStream>?, asked: Int, before: List<MediaStream>?): Int? {
	val old = before.ownAudio()
	val new = now.ownAudio()
	val place = old.indexOfFirst { it.index == asked }
	// The same tracks, numbered anew
	if (place >= 0 && old.map { it.language } == new.map { it.language }) return new[place].index
	// Another file (the next episode): the same language. Language unknown: the number, if it is sound at all
	val language = audioTrack(before, asked)?.language
	val there = audioTrack(now, asked)
	if (language == null || there?.language == language) return there?.index
	return now.audio().firstOrNull { it.language == language }?.index
}
