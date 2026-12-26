package org.jellyfin.androidtv.ui.activity

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.jellyfin.androidtv.data.repository.ActivityResponse

/** A download card's small line: quality, size left and, while it runs, the speed (server #908). */
class DownloadSublineTests : FunSpec({
	val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

	test("a running download shows its speed after the size") {
		val response = json.decodeFromString<ActivityResponse>(
			"""{"downloads":[{"title":"Dune","quality":"Bluray-1080p","size_remaining":"3.7 GB","speed":"7.0 MB/s"}]}"""
		)
		downloadSubline(response.downloads.single()) shouldBe "Bluray-1080p • 3.7 GB • 7.0 MB/s"
	}

	test("no speed (queued, paused, an older server): the line is as before") {
		val response = json.decodeFromString<ActivityResponse>(
			"""{"downloads":[{"title":"Dune","quality":"Bluray-1080p","size_remaining":"3.7 GB","speed":""},
			{"title":"Alien","size_remaining":"1.0 GB"}]}"""
		)
		response.downloads.map { downloadSubline(it) } shouldBe listOf("Bluray-1080p • 3.7 GB", "1.0 GB")
	}
})
