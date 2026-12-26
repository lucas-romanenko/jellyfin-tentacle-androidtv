package org.jellyfin.androidtv.ui.itemdetail.v2

import java.util.Locale

/**
 * "Get a better copy" (server #906): what Jellyfin already knows about a
 * film's stream, without opening it: "1080p · 3.5 Mbps", or null when nobody
 * has played it yet (no video size known).
 */
fun streamQualityLabel(width: Int?, height: Int?, bitrate: Int?): String? {
	val w = width?.takeIf { it > 0 } ?: return null
	val h = height ?: 0
	val res = when {
		w >= 3200 || h >= 1800 -> "2160p"
		w >= 1800 || h >= 1000 -> "1080p"
		w >= 1200 || h >= 700 -> "720p"
		h > 0 -> "${h}p"
		else -> "SD"
	}
	val bps = bitrate ?: 0
	return if (bps > 0) String.format(Locale.US, "%s · %.1f Mbps", res, bps / 1e6) else res
}
