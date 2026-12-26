package org.jellyfin.androidtv.ui.startup

import android.content.Intent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.auth.repository.Session
import java.util.UUID

/**
 * Android ended the app's process in the background; the launcher icon goes back to the page the
 * person was on, as it does while the process lives (#278), never to another person's page.
 */
class SavedScreensTests : FunSpec({
	val leanback = setOf(Intent.CATEGORY_LEANBACK_LAUNCHER)

	fun leaves(
		action: String? = Intent.ACTION_MAIN,
		categories: Set<String>? = leanback,
		isTaskRoot: Boolean = false,
		destinationRequested: Boolean = false,
		updateRequested: Boolean = false,
		userPicked: Boolean = false,
	) = leavesSavedScreens(action, categories, isTaskRoot, destinationRequested, updateRequested, userPicked)

	test("the launcher icon on top of the app's earlier screens leaves them to come back") {
		leaves() shouldBe true
		leaves(categories = setOf(Intent.CATEGORY_LAUNCHER)) shouldBe true
	}

	test("a fresh start (the task's root, e.g. after the exit question) opens Home") {
		leaves(isTaskRoot = true) shouldBe false
	}

	test("a launcher card, a voice search and the update notification open what they ask for") {
		leaves(destinationRequested = true) shouldBe false
		leaves(action = Intent.ACTION_SEARCH, categories = null) shouldBe false
		leaves(action = Intent.ACTION_VIEW, categories = null) shouldBe false
		leaves(updateRequested = true) shouldBe false
	}

	test("switch user and sign out aren't the launcher; the user selection or a PIN opens Home") {
		leaves(action = null, categories = null) shouldBe false
		leaves(userPicked = true) shouldBe false
	}

	val server = UUID.fromString("11111111-1111-1111-1111-111111111111")
	val alice = SavedScreens.owner(Session(UUID.fromString("22222222-2222-2222-2222-222222222222"), server, "t"))
	val bob = SavedScreens.owner(Session(UUID.fromString("33333333-3333-3333-3333-333333333333"), server, "t"))
	val aliceElsewhere = SavedScreens.owner(
		Session(UUID.fromString("22222222-2222-2222-2222-222222222222"), UUID.fromString("44444444-4444-4444-4444-444444444444"), "t")
	)

	test("the same person: their page comes back") {
		keepsSavedScreens(resumeFor = alice, processEnded = true, savedOwner = alice) shouldBe true
	}

	test("another person, or the same id on another server: Home") {
		keepsSavedScreens(resumeFor = bob, processEnded = true, savedOwner = alice) shouldBe false
		keepsSavedScreens(resumeFor = aliceElsewhere, processEnded = true, savedOwner = alice) shouldBe false
	}

	test("screens saved without an owner (an older version): Home") {
		keepsSavedScreens(resumeFor = alice, processEnded = true, savedOwner = null) shouldBe false
	}

	test("nothing left for anyone, or no screens came back: Home") {
		keepsSavedScreens(resumeFor = null, processEnded = true, savedOwner = alice) shouldBe false
		keepsSavedScreens(resumeFor = alice, processEnded = false, savedOwner = alice) shouldBe false
	}

	test("what StartupActivity left is read once") {
		SavedScreens.resumeFor = alice
		SavedScreens.take() shouldBe alice
		SavedScreens.take() shouldBe null
	}
})
