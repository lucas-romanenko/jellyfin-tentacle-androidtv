package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain

/**
 * Theme music plays on Jellyfin 12, where legacy authorization is off by default
 * and `?api_key=` alone is refused (401); `?ApiKey=` works on 10.11 and 12 (#1013).
 * `api_key` stays for Emby: MediaPlayer fetches the URL itself, past EmbyCompatInterceptor.
 */
class ThemeSongUrlTests : FunSpec({
	test("the token goes in ApiKey, which Jellyfin 12 takes") {
		themeSongUrl("http://jf:8096", "abc", "tok") shouldContain "ApiKey=tok"
	}

	test("and in api_key for Emby") {
		themeSongUrl("http://jf:8096", "abc", "tok") shouldContain "api_key=tok"
	}

	test("a low-bitrate static stream of the theme song") {
		themeSongUrl("http://jf:8096", "abc", "tok") shouldContain "http://jf:8096/Audio/abc/stream?static=true&audioCodec=mp3&audioBitrate=128000"
	}
})
