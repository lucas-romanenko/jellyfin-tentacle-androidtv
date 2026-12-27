package org.jellyfin.androidtv.ui.playlist

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFields

class AddToPlaylistListingTests : FunSpec({
	test("the listing doesn't ask for every playlist's watched state") {
		val request = playlistsToAddTo()
		request.enableUserData shouldBe false
		request.includeItemTypes shouldBe setOf(BaseItemKind.PLAYLIST)
		request.recursive shouldBe true
	}

	test("it still asks which playlists the person may change") {
		playlistsToAddTo().fields!! shouldContain ItemFields.CAN_DELETE
	}

	test("a listing that failed isn't told as having no playlists") {
		noPlaylistsText(failed = true) shouldNotBe noPlaylistsText(failed = false)
		noPlaylistsText(failed = false) shouldBe "No playlists found. Create a new one!"
	}
})
