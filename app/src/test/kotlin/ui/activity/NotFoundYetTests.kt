package org.jellyfin.androidtv.ui.activity

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.jellyfin.androidtv.data.repository.ActivityResponse

/** Activity's "Not found yet" row (server #907). */
class NotFoundYetTests : FunSpec({
	val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

	test("titles flagged not_found move to their own row, in order") {
		val body = """{"searching": [
			{"title": "Heat", "tmdb_id": 949},
			{"title": "Rare", "tmdb_id": 5, "not_found": {"line": "Searched 4 times over 5 days. Nobody has uploaded it yet.", "checks": 4, "days": 5}},
			{"title": "Lost", "media_type": "series", "tmdb_id": 4607}
		]}"""
		val (searching, notFound) = splitNotFound(json.decodeFromString<ActivityResponse>(body).searching)
		searching.map { it.title } shouldBe listOf("Heat", "Lost")
		notFound.map { it.title } shouldBe listOf("Rare")
		notFound[0].notFound?.line shouldBe "Searched 4 times over 5 days. Nobody has uploaded it yet."
		notFound[0].notFound?.days shouldBe 5
	}

	test("a server from before it: everything stays under Searching") {
		val body = """{"searching": [{"title": "Heat", "tmdb_id": 949}]}"""
		val (searching, notFound) = splitNotFound(json.decodeFromString<ActivityResponse>(body).searching)
		searching.size shouldBe 1
		notFound.size shouldBe 0
	}
})
