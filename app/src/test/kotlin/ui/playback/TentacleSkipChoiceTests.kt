package org.jellyfin.androidtv.ui.playback.segment

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.jellyfin.sdk.model.api.MediaSegmentType.COMMERCIAL
import org.jellyfin.sdk.model.api.MediaSegmentType.INTRO
import org.jellyfin.sdk.model.api.MediaSegmentType.OUTRO
import org.jellyfin.androidtv.ui.playback.segment.MediaSegmentAction.ASK_TO_SKIP
import org.jellyfin.androidtv.ui.playback.segment.MediaSegmentAction.NOTHING
import org.jellyfin.androidtv.ui.playback.segment.MediaSegmentAction.SKIP

/** The person's Skip intro / Skip credits choice from Tentacle becomes this device's segment actions. */
class TentacleSkipChoiceTests : FunSpec({
	test("button, by itself and off") {
		tentacleSkipChoice("""{"subtitle_languages":["eng"],"skip_intro":"auto","skip_credits":"button"}""")?.actions shouldBe
			mapOf(INTRO to SKIP, OUTRO to ASK_TO_SKIP)
		tentacleSkipChoice("""{"skip_intro":"off","skip_credits":"off"}""")?.actions shouldBe
			mapOf(INTRO to NOTHING, OUTRO to NOTHING)
	}

	test("anything else leaves the device's own setting") {
		tentacleSkipChoice(null) shouldBe null
		tentacleSkipChoice("") shouldBe null
		tentacleSkipChoice("not json") shouldBe null
		tentacleSkipChoice("""{"detail":"Not found"}""") shouldBe null
		tentacleSkipChoice("""{"skip_intro":"sometimes","skip_credits":"auto"}""") shouldBe null
	}

	test("own: which fields the person set; without it, all count as theirs") {
		tentacleSkipChoice(
			"""{"skip_intro":"auto","skip_credits":"button","own":{"subtitle_languages":true,"skip_intro":true,"skip_credits":false}}""",
		)?.own shouldBe setOf(INTRO)
		tentacleSkipChoice("""{"skip_intro":"auto","skip_credits":"button"}""")?.own shouldBe setOf(INTRO, OUTRO)
	}

	// #255: a TV whose skip was set to automatic by hand (before the setting moved to Tentacle) got
	// the household's "button" after one play, for a person who never chose in Tentacle.
	test("a value set by hand on the TV stays until the person chooses in Tentacle") {
		val household = TentacleSkipChoice(mapOf(INTRO to ASK_TO_SKIP, OUTRO to ASK_TO_SKIP), own = emptySet())
		skipActionsToFollow(household, device = mapOf(INTRO to SKIP, OUTRO to SKIP), followed = emptyMap()) shouldBe emptyMap()

		val chosen = household.copy(own = setOf(INTRO))
		skipActionsToFollow(chosen, device = mapOf(INTRO to SKIP, OUTRO to SKIP), followed = emptyMap()) shouldBe
			mapOf(INTRO to ASK_TO_SKIP)
	}

	test("the household's starting point still reaches a TV that never set it by hand") {
		val kids = TentacleSkipChoice(mapOf(INTRO to SKIP, OUTRO to ASK_TO_SKIP), own = emptySet())
		// The device's own start value
		skipActionsToFollow(kids, device = mapOf(INTRO to ASK_TO_SKIP, OUTRO to ASK_TO_SKIP), followed = emptyMap()) shouldBe
			mapOf(INTRO to SKIP, OUTRO to ASK_TO_SKIP)
		// What it followed before: the household changed its starting point since
		val now = TentacleSkipChoice(mapOf(INTRO to NOTHING, OUTRO to ASK_TO_SKIP), own = emptySet())
		skipActionsToFollow(now, device = mapOf(INTRO to SKIP, OUTRO to ASK_TO_SKIP), followed = mapOf(INTRO to SKIP)) shouldBe
			mapOf(INTRO to NOTHING, OUTRO to ASK_TO_SKIP)
	}

	// #875: ad breaks in Live TV recordings, Tentacle's skip_ads
	test("commercials follow skip_ads; an older Tentacle without it leaves the device's own") {
		tentacleSkipChoice("""{"skip_intro":"button","skip_credits":"button","skip_ads":"auto"}""")?.actions shouldBe
			mapOf(INTRO to ASK_TO_SKIP, OUTRO to ASK_TO_SKIP, COMMERCIAL to SKIP)
		tentacleSkipChoice("""{"skip_intro":"button","skip_credits":"off"}""")?.actions shouldBe
			mapOf(INTRO to ASK_TO_SKIP, OUTRO to NOTHING)
		tentacleSkipChoice("""{"skip_intro":"button","skip_credits":"off","skip_ads":"sometimes"}""")?.actions shouldBe
			mapOf(INTRO to ASK_TO_SKIP, OUTRO to NOTHING)
		tentacleSkipChoice(
			"""{"skip_intro":"auto","skip_credits":"button","skip_ads":"off","own":{"skip_intro":false,"skip_ads":true}}""",
		)?.own shouldBe setOf(COMMERCIAL)
	}

	test("the household's Skip commercial button reaches a TV that starts with nothing for commercials") {
		val household = TentacleSkipChoice(mapOf(COMMERCIAL to ASK_TO_SKIP), own = emptySet())
		skipActionsToFollow(household, device = mapOf(COMMERCIAL to NOTHING), followed = emptyMap()) shouldBe
			mapOf(COMMERCIAL to ASK_TO_SKIP)
		// Set to "skip" by hand on this TV: stays until the person chooses in Tentacle
		skipActionsToFollow(household, device = mapOf(COMMERCIAL to SKIP), followed = emptyMap()) shouldBe emptyMap()
	}

	// #255: play start waited for Tentacle's answer, up to its 3 s call timeout, on every play.
	test("play start waits for a slow answer a short time only; the answer comes later") {
		coroutineScope {
			val late = CompletableDeferred<String?>()
			val answer = async { delay(3_000); "auto" }
			val started = System.nanoTime()
			answer.forPlayStart(SKIP_CHOICE_WAIT_MS) { late.complete(it) } shouldBe null
			(System.nanoTime() - started) / 1_000_000 shouldBeLessThan 1_000L
			late.await() shouldBe "auto"
		}
	}

	test("an answer within the wait is used for this play") {
		coroutineScope {
			var lateCalled = false
			val answer = async { delay(50); "button" }
			answer.forPlayStart(SKIP_CHOICE_WAIT_MS) { lateCalled = true } shouldBe "button"
			val none = async<String?> { null }
			none.forPlayStart(SKIP_CHOICE_WAIT_MS) { lateCalled = true } shouldBe null
			lateCalled shouldBe false
		}
	}
})
