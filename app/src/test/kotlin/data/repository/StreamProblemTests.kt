package org.jellyfin.androidtv.data.repository

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** Why a stream can't open, as the Tentacle server words it. */
class StreamProblemTests : FunSpec({
	test("a known reason becomes one plain line") {
		val body = """{"problem":{"reason":"expired","title":"Streaming is off","text":"The streaming service ended on 30 Dec. Lucas knows.","extra":1}}"""
		val problem = parseStreamProblem(200, body)
		problem?.reason shouldBe "expired"
		streamProblemNotice(problem) shouldBe "Streaming is off. The streaming service ended on 30 Dec. Lucas knows."
	}

	test("nothing known, errors and older servers show nothing") {
		parseStreamProblem(200, """{"problem":null}""") shouldBe null
		parseStreamProblem(200, """{}""") shouldBe null
		parseStreamProblem(404, """{"problem":{"reason":"busy","title":"Busy","text":"x"}}""") shouldBe null
		parseStreamProblem(200, "not json") shouldBe null
		parseStreamProblem(200, null) shouldBe null
		parseStreamProblem(200, """{"problem":{"reason":"busy","title":" ","text":""}}""") shouldBe null
		streamProblemNotice(null) shouldBe null
	}

	test("title or text alone") {
		streamProblemNotice(StreamProblem("busy", "In use right now.", "")) shouldBe "In use right now"
		streamProblemNotice(StreamProblem("busy", "", "A recording is using it.")) shouldBe "A recording is using it."
	}
})
