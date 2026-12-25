package org.jellyfin.androidtv.ui.playback

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.TimeUnit

/**
 * Jellyfin sends no byte of a subtitle it must extract first until the extraction is done,
 * and waits up to 20 minutes for it. With the player's 30 s read timeout Media3 failed four
 * times in about two minutes and switched the text track off for the rest of the film (#261).
 * Subtitle requests get a read timeout above the server's wait; everything else keeps the
 * client's own, which a stalled video stream needs.
 */
const val SUBTITLE_READ_TIMEOUT_MINUTES = 25L

fun isSubtitleRequest(path: String): Boolean = path.contains("/subtitles/", ignoreCase = true)

class SubtitleReadTimeoutInterceptor(
	private val timeout: Long = SUBTITLE_READ_TIMEOUT_MINUTES,
	private val unit: TimeUnit = TimeUnit.MINUTES,
) : Interceptor {
	override fun intercept(chain: Interceptor.Chain): Response {
		val request = chain.request()
		if (!isSubtitleRequest(request.url.encodedPath)) return chain.proceed(request)
		return chain.withReadTimeout(timeout.toInt(), unit).proceed(request)
	}
}

fun OkHttpClient.withSubtitleReadTimeout(
	timeout: Long = SUBTITLE_READ_TIMEOUT_MINUTES,
	unit: TimeUnit = TimeUnit.MINUTES,
): OkHttpClient = newBuilder().addInterceptor(SubtitleReadTimeoutInterceptor(timeout, unit)).build()
