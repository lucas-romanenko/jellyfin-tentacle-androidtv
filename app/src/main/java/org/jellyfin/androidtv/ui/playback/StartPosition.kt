package org.jellyfin.androidtv.ui.playback

/** How far before the asked position the first picture may be and still count as "opened there" */
private const val START_TOLERANCE_MS = 1_000L

/**
 * Where the player opens a stream (ms), 0 for its own default. A resumed film or episode is opened at
 * its resume point: opened at 0:00 and moved once the first picture was there, the start was loaded for
 * nothing, and a title the server converts was converted twice, which took seconds.
 *
 * Not for live TV (no position), a recording still recording (its remux may not have reached the
 * position yet) or a SyncPlay group (the seek after the start is what the group is told).
 */
fun openStreamAt(positionMs: Long, isLiveTv: Boolean, isGrowingRecording: Boolean, inSyncPlayGroup: Boolean): Long =
	if (isLiveTv || isGrowingRecording || inSyncPlayGroup) 0 else positionMs.coerceAtLeast(0)

/**
 * Whether a stream opened at [askedMs] really began there. One that can't be sought begins at 0:00
 * whatever was asked, and needs the seek (a new stream from the server) after all.
 */
fun startedAt(currentMs: Long, askedMs: Long): Boolean = currentMs >= askedMs - START_TOLERANCE_MS
