package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.data.compat.PlaybackException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.TimeoutException

/** A film whose server doesn't answer waits for it; a refusal is said at once. */
class PlaybackInfoRetryTests : FunSpec({
	test("no answer, or the 503 of a server starting up: asked again") {
		canAskPlaybackInfoAgain(TimeoutException("x"), 0) shouldBe true
		for (status in 502..504) canAskPlaybackInfoAgain(InvalidStatusException(status), 0) shouldBe true
	}

	test("an answer about this title isn't asked again") {
		for (status in listOf(400, 401, 403, 404, 500)) canAskPlaybackInfoAgain(InvalidStatusException(status), 0) shouldBe false
		canAskPlaybackInfoAgain(PlaybackException(), 0) shouldBe false
		canAskPlaybackInfoAgain(IllegalStateException(), 0) shouldBe false
	}

	test("not for ever") {
		canAskPlaybackInfoAgain(TimeoutException("x"), PLAYBACK_INFO_RETRIES) shouldBe false
	}

	test("given up on, it is still a server that doesn't answer; a refusal after the wait is a refusal") {
		isServerNotAnswering(TimeoutException("x")) shouldBe true
		isServerNotAnswering(InvalidStatusException(503)) shouldBe true
		isServerNotAnswering(InvalidStatusException(401)) shouldBe false
		isServerNotAnswering(PlaybackException()) shouldBe false
	}

	test("no error at all (an answer without a stream) is not a server that doesn't answer") {
		isServerNotAnswering(null) shouldBe false
	}
})
