package org.jellyfin.androidtv.ui.browsing.v2

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.util.UUID

private fun song() = BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.AUDIO)

// #315: the Music page showed only a spinner for 18 s or more while its Playlists row loaded.
class MusicBrowseLoadingTests : FunSpec({
	test("the playlists row doesn't ask for every playlist's watched state") {
		val request = musicPlaylistsRequest()
		request.enableUserData shouldBe false
		request.includeItemTypes shouldBe setOf(BaseItemKind.PLAYLIST)
		request.recursive shouldBe true
	}

	test("the first row with items shows the page while the other rows are still loading") {
		val loading = MusicBrowseUiState(isLoading = true)
		loading.withRow { copy(latestAudio = listOf(song())) }.isLoading shouldBe false
	}

	test("an empty row keeps the spinner until the rest are done") {
		val loading = MusicBrowseUiState(isLoading = true)
		loading.withRow { copy(lastPlayed = emptyList()) }.isLoading shouldBe true
	}

	test("a row that arrives after the page is shown keeps it shown") {
		val shown = MusicBrowseUiState(isLoading = false, latestAudio = listOf(song()))
		shown.withRow { copy(playlists = emptyList()) }.isLoading shouldBe false
	}
})
