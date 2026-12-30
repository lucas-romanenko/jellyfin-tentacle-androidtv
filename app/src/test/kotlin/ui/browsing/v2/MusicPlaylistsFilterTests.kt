package org.jellyfin.androidtv.ui.browsing.v2

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.util.UUID

private fun playlist(name: String, providerIds: Map<String, String?>? = null, genres: List<String>? = null) =
	BaseItemDto(id = UUID.randomUUID(), name = name, type = BaseItemKind.PLAYLIST, providerIds = providerIds, genres = genres)

// #317: the Music page's Playlists row showed Tentacle's own film, show and YouTube lists.
class MusicPlaylistsFilterTests : FunSpec({
	test("only the playlist Tentacle marked as its own is dropped") {
		val tentacle = playlist("Netflix Movies", mapOf("Tentacle" to "managed"))
		val none = playlist("Road trip")
		val other = playlist("Imported", mapOf("Tmdb" to "123"))
		musicPlaylists(listOf(tentacle, none, other)).map { it.name } shouldBe listOf("Road trip", "Imported")
	}

	test("the mark is matched without regard to case") {
		musicPlaylists(listOf(playlist("Marvel TV", mapOf("tentacle" to "managed")))).shouldBeEmpty()
	}

	test("an empty mark is not Tentacle's") {
		musicPlaylists(listOf(playlist("Mine", mapOf("Tentacle" to "")))).size shouldBe 1
	}

	test("a list of only YouTube videos is dropped, a mixed one stays") {
		val channel = playlist("Some channel", genres = listOf("YouTube"))
		val mixed = playlist("Mixed", genres = listOf("YouTube", "Rock"))
		musicPlaylists(listOf(channel, mixed)).map { it.name } shouldBe listOf("Mixed")
	}

	test("with only Tentacle's lists the row is empty and the page still leaves the spinner") {
		val rows = musicPlaylists(listOf(playlist("Netflix Movies", mapOf("Tentacle" to "managed"))))
		rows.shouldBeEmpty()
		val page = MusicBrowseUiState(isLoading = true).withRow { copy(playlists = rows) }
		page.playlists.shouldBeEmpty()
		page.copy(isLoading = false).isLoading shouldBe false
	}
})
