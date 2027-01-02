package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import java.time.LocalDateTime
import java.util.UUID

/** Record in the live player, after the programme changed while the channel stayed on. */
class ProgramOnNowTests : FunSpec({
	val now = LocalDateTime.of(2027, 1, 1, 19, 5)

	fun channel(end: LocalDateTime?, program: Boolean = true) = BaseItemDto(
		id = UUID(0, 1),
		type = BaseItemKind.TV_CHANNEL,
		currentProgram = if (program) BaseItemDto(id = UUID(0, 2), type = BaseItemKind.PROGRAM, endDate = end) else null,
	)

	test("a programme is over from its end on; without an end it isn't") {
		hasEnded(now.minusMinutes(5), now) shouldBe true
		hasEnded(now, now) shouldBe true
		hasEnded(now.plusSeconds(1), now) shouldBe false
		hasEnded(null, now) shouldBe false
	}

	test("Record takes the programme the server has on now") {
		programToRecord(channel(now.plusHours(2)), now)?.id shouldBe UUID(0, 2)
		programToRecord(channel(null), now)?.id shouldBe UUID(0, 2)
	}

	test("nothing is booked in a gap of the guide, or for a programme that is over") {
		programToRecord(channel(null, program = false), now) shouldBe null
		programToRecord(channel(now.minusMinutes(1)), now) shouldBe null
	}
})
