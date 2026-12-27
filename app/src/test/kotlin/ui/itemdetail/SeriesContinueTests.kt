package org.jellyfin.androidtv.ui.itemdetail.v2

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.Response
import org.jellyfin.sdk.api.client.exception.TimeoutException
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.api.operations.ItemsApi
import org.jellyfin.sdk.api.operations.TvShowsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFilter
import org.jellyfin.sdk.model.api.UserItemDataDto
import java.time.LocalDateTime
import java.util.UUID

/** Play on a series goes on with the episode the viewer left, not with Next Up's first episode. */
class SeriesContinueTests : FunSpec({
	val evening = LocalDateTime.of(2026, 1, 10, 21, 0)

	fun episode(name: String, minutes: Long = 0, played: Boolean = false, at: LocalDateTime? = null, numbered: Boolean = true): BaseItemDto {
		val id = UUID.randomUUID()
		return BaseItemDto(
			id = id,
			name = name,
			type = BaseItemKind.EPISODE,
			parentIndexNumber = name.substringAfter('S').substringBefore('E').toInt().takeIf { numbered },
			indexNumber = name.substringAfter('E').toInt().takeIf { numbered },
			userData = UserItemDataDto(
				playbackPositionTicks = minutes * 60 * 10_000_000,
				playCount = 1,
				isFavorite = false,
				played = played,
				lastPlayedDate = at,
				key = id.toString(),
				itemId = id,
			),
		)
	}

	fun result(vararg items: BaseItemDto?) = Response(
		BaseItemDtoQueryResult(items = items.filterNotNull(), totalRecordCount = 0, startIndex = 0), 200, emptyMap(),
	)

	val items = mockk<ItemsApi>()
	val shows = mockk<TvShowsApi>()
	val api = mockk<ApiClient>()

	/** What the view model picks when the server answers these three. */
	suspend fun pick(halfWatched: BaseItemDto?, finished: BaseItemDto?, nextUp: BaseItemDto?): BaseItemDto? {
		coEvery { items.getItems(parentId = any(), recursive = true, includeItemTypes = any(), filters = setOf(ItemFilter.IS_RESUMABLE), sortBy = any(), sortOrder = any(), fields = any(), limit = 1) } returns result(halfWatched)
		coEvery { items.getItems(parentId = any(), recursive = true, includeItemTypes = any(), filters = setOf(ItemFilter.IS_PLAYED), sortBy = any(), sortOrder = any(), fields = any(), limit = 1) } returns result(finished)
		coEvery { shows.getNextUp(seriesId = any(), fields = any(), limit = 1) } returns result(nextUp)
		return ItemDetailsViewModel(api, mockk()).findEpisodeToContinue(UUID.randomUUID())
	}

	beforeTest {
		clearMocks(items, shows)
		mockkStatic("org.jellyfin.sdk.api.client.extensions.ApiClientExtensionsKt")
		every { api.itemsApi } returns items
		every { api.tvShowsApi } returns shows
	}
	afterTest { unmockkAll() }

	test("nothing finished yet: the half-watched episode, not the first one Next Up answers") {
		val s4e2 = episode("S4E2", minutes = 15, at = evening)
		pick(halfWatched = s4e2, finished = null, nextUp = episode("S1E1", minutes = 14, at = evening.minusHours(1)))?.name shouldBe "S4E2"
	}

	test("the half-watched episode was watched after the last finished one") {
		pick(
			halfWatched = episode("S2E5", minutes = 20, at = evening),
			finished = episode("S1E3", played = true, at = evening.minusDays(3)),
			nextUp = episode("S1E4"),
		)?.name shouldBe "S2E5"
	}

	test("an old half-watched episode doesn't pull the viewer back") {
		pick(
			halfWatched = episode("S1E2", minutes = 2, at = evening.minusDays(9)),
			finished = episode("S2E8", played = true, at = evening),
			nextUp = episode("S2E9"),
		)?.name shouldBe "S2E9"
	}

	test("the same without season and episode numbers") {
		pick(
			halfWatched = episode("S1E2", minutes = 2, at = evening.minusDays(9), numbered = false),
			finished = episode("S2E8", played = true, at = evening, numbered = false),
			nextUp = episode("S2E9", numbered = false),
		)?.name shouldBe "S2E9"
	}

	test("earlier episodes marked as watched by hand: still in the half-watched one") {
		pick(
			halfWatched = episode("S2E3", minutes = 20, at = evening.minusDays(1)),
			finished = episode("S1E9", played = true, at = evening),
			nextUp = episode("S2E1"),
		)?.name shouldBe "S2E3"
		pick(
			halfWatched = episode("S2E3", minutes = 20, at = evening.minusDays(1)),
			finished = episode("S2E1", played = true, at = evening),
			nextUp = episode("S2E2"),
		)?.name shouldBe "S2E3"
	}

	test("everything else finished: the half-watched one, not the first episode again") {
		pick(
			halfWatched = episode("S1E9", minutes = 9, at = evening.minusDays(1)),
			finished = episode("S2E8", played = true, at = evening),
			nextUp = null,
		)?.name shouldBe "S1E9"
	}

	test("nothing half-watched: Next Up, without asking for the finished episodes") {
		pick(halfWatched = null, finished = null, nextUp = episode("S1E1"))?.name shouldBe "S1E1"
		coVerify(exactly = 0) { items.getItems(parentId = any(), recursive = any(), includeItemTypes = any(), filters = setOf(ItemFilter.IS_PLAYED), sortBy = any(), sortOrder = any(), fields = any(), limit = any()) }
	}

	test("Next Up empty: the half-watched episode still plays") {
		pick(halfWatched = episode("S1E9", minutes = 9, at = evening), finished = null, nextUp = null)?.name shouldBe "S1E9"
	}

	test("the server doesn't answer the extra question: Next Up, as before") {
		coEvery { items.getItems(parentId = any(), recursive = any(), includeItemTypes = any(), filters = any(), sortBy = any(), sortOrder = any(), fields = any(), limit = any()) } throws TimeoutException("no answer", null)
		coEvery { shows.getNextUp(seriesId = any(), fields = any(), limit = 1) } returns result(episode("S1E1"))
		ItemDetailsViewModel(api, mockk()).findEpisodeToContinue(UUID.randomUUID())?.name shouldBe "S1E1"
	}
})
