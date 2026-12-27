package org.jellyfin.androidtv.ui.livetv

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaType
import org.jellyfin.sdk.model.api.UserItemDataDto
import java.util.UUID

private fun channel(n: Int, favorite: Boolean = false, plays: Int = 0): BaseItemDto {
	val id = UUID.fromString("%08d-0000-4000-8000-000000000000".format(n))
	return BaseItemDto(
		id = id,
		type = BaseItemKind.TV_CHANNEL,
		mediaType = MediaType.VIDEO,
		name = "Channel $n",
		userData = UserItemDataDto(
			playbackPositionTicks = 0,
			playCount = plays,
			isFavorite = favorite,
			played = false,
			key = "$n",
			itemId = id,
		),
	)
}

private fun List<BaseItemDto>.numbers() = map { it.name!!.removePrefix("Channel ").toInt() }

/** The All view: favourites at the top, and every other channel keeps its place whether it was watched or not. */
class GuideFavoritesFirstTests : FunSpec({
	val all = (1..40).map { channel(it, favorite = it == 7 || it == 33, plays = if (it % 5 == 0) 3 else 0) }

	test("favourites come first, the rest in the order it came") {
		favoritesFirst(all).numbers() shouldBe listOf(7, 33) + (1..40).filterNot { it == 7 || it == 33 }
	}

	test("a watched channel keeps its place") {
		favoritesFirst(listOf(channel(1), channel(2), channel(3, plays = 9))).numbers() shouldBe listOf(1, 2, 3)
	}

	test("the first page is the top of the whole list, so its rows stay when the rest comes") {
		for (pageSize in 1..40) {
			val page = firstGuideRows(all.filter { it.userData!!.isFavorite }, all.take(pageSize), pageSize)
			page.numbers() shouldBe favoritesFirst(all).take(pageSize).numbers()
		}
	}

	test("no favourites: the plain first page") {
		firstGuideRows(emptyList(), all.take(10), 10).numbers() shouldBe (1..10).toList()
	}
})
