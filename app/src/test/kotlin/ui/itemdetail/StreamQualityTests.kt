package org.jellyfin.androidtv.ui.itemdetail

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.ui.itemdetail.v2.streamQualityLabel

/** The stream line in "Get a better copy" (server #906). */
class StreamQualityTests : FunSpec({
	test("a played 1080p stream says its resolution and bitrate") {
		streamQualityLabel(1920, 1080, 3_500_000) shouldBe "1080p · 3.5 Mbps"
	}
	test("a 4K stream with no bitrate") {
		streamQualityLabel(3840, 2160, null) shouldBe "2160p"
	}
	test("a cropped widescreen 1080p film is still 1080p") {
		streamQualityLabel(1920, 800, 0) shouldBe "1080p"
	}
	test("a stream nobody has played says nothing") {
		streamQualityLabel(null, null, null) shouldBe null
		streamQualityLabel(0, 0, 5_000_000) shouldBe null
	}
	test("small streams") {
		streamQualityLabel(1280, 720, null) shouldBe "720p"
		streamQualityLabel(720, 480, null) shouldBe "480p"
	}
})
