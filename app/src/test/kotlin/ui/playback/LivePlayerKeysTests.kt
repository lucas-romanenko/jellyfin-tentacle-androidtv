package org.jellyfin.androidtv.ui.playback

import android.view.KeyEvent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.UUID

class LivePlayerKeysTests : FunSpec({
	val playing = UUID(0, 2)
	val other = UUID(0, 3)

	test("PLAY in the guide over the picture goes to the channel selected") {
		channelForPlayKey(KeyEvent.KEYCODE_MEDIA_PLAY, other, playing) shouldBe other
		channelForPlayKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, other, playing) shouldBe other
	}

	test("on the channel already playing it still plays and pauses; PAUSE never changes the channel") {
		channelForPlayKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, playing, playing) shouldBe null
		channelForPlayKey(KeyEvent.KEYCODE_MEDIA_PAUSE, other, playing) shouldBe null
		channelForPlayKey(KeyEvent.KEYCODE_MEDIA_PLAY, null, playing) shouldBe null
	}

	test("play and pause keys") {
		listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE).all(::isPlayPauseKey) shouldBe true
		isPlayPauseKey(KeyEvent.KEYCODE_DPAD_CENTER) shouldBe false
	}

	test("MENU and Y open the live guide on a live channel, not over a film or a recording") {
		opensLiveGuide(KeyEvent.KEYCODE_MENU, isLiveTv = true) shouldBe true
		opensLiveGuide(KeyEvent.KEYCODE_BUTTON_Y, isLiveTv = true) shouldBe true
		opensLiveGuide(KeyEvent.KEYCODE_BUTTON_Y, isLiveTv = false) shouldBe false
		opensLiveGuide(KeyEvent.KEYCODE_MENU, isLiveTv = false) shouldBe false
	}
})
