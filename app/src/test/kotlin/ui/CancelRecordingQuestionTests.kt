package org.jellyfin.androidtv.ui

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.androidtv.R
import java.time.LocalDateTime

class CancelRecordingQuestionTests : FunSpec({
	val now = LocalDateTime.of(2026, 12, 20, 19, 0)

	test("a programme still to come asks plainly") {
		cancelRecordingQuestion(now.plusMinutes(1), now) shouldBe R.string.msg_cancel_recording
	}

	test("one that has started says the recording stops") {
		cancelRecordingQuestion(now.minusMinutes(30), now) shouldBe R.string.msg_cancel_recording_in_progress
	}

	test("one starting this minute is recording") {
		cancelRecordingQuestion(now, now) shouldBe R.string.msg_cancel_recording_in_progress
	}

	test("no start time asks plainly") {
		cancelRecordingQuestion(null, now) shouldBe R.string.msg_cancel_recording
	}
})
