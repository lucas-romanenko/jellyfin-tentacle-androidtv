package org.jellyfin.androidtv.data.compat

import org.jellyfin.sdk.model.api.MediaStream

class VideoOptions : AudioOptions() {
	var audioStreamIndex: Int? = null
	/** The track list [audioStreamIndex] was picked from: another list can number the same sound differently (AudioTracks.kt). */
	var audioStreamIndexFrom: List<MediaStream>? = null
	var subtitleStreamIndex: Int? = null
}
