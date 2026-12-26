package org.jellyfin.androidtv.ui.playback

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** #251: subtitles Tentacle gets ready for a streamed title reach the TV's player. */
class TentacleSubtitlesTests : FunSpec({
	val english = SubtitlePrefs(listOf("eng"), "always", mapOf("eng" to "English", "fre" to "French"))

	test("prefs: Tentacle's answer, names keyed by language") {
		val p = tentacleSubtitlePrefs(
			"""{"subtitle_languages":["eng","fre"],"subtitle_mode":"foreign","skip_intro":"button",
			|"languages":[{"code":"eng","name":"English","own_name":"English"},{"code":"fre","name":"French","own_name":"Français"}]}""".trimMargin(),
		)
		p?.languages shouldBe listOf("eng", "fre")
		p?.mode shouldBe "foreign"
		p?.name("fra") shouldBe "French"
		p?.name("xyz") shouldBe "xyz"
	}

	test("prefs: anything that isn't Tentacle's answer is null") {
		tentacleSubtitlePrefs(null) shouldBe null
		tentacleSubtitlePrefs("nope") shouldBe null
		tentacleSubtitlePrefs("""{"detail":"Tentacle didn't answer"}""") shouldBe null
		tentacleSubtitlePrefs("""{"subtitle_languages":["eng"]}""") shouldBe null
	}

	test("status: state, full-subtitle languages, progress") {
		val s = tentacleSubtitleStatus(
			"""{"state":"running","files":[{"language":"eng","forced":false},{"language":"fre","forced":true}],"percent":34,"seconds_left":120}""",
		)
		s shouldBe SubtitleStatus("running", setOf("eng"), percent = 34, secondsLeft = 120)
		s?.working shouldBe true
		tentacleSubtitleStatus("""{"state":"done","files":[]}""")?.working shouldBe false
		tentacleSubtitleStatus("""{"files":[]}""") shouldBe null
	}

	test("languages: two-letter, B and T codes are the same language; und is none") {
		sameLanguage("fra", "fre") shouldBe true
		sameLanguage("en", "eng") shouldBe true
		sameLanguage("de-DE", "ger") shouldBe true
		sameLanguage("eng", "fre") shouldBe false
		sameLanguage("und", "und") shouldBe false
		sameLanguage("nor", "nob") shouldBe true
		sameLanguage("nb", "no") shouldBe true
		sameLanguage(null, "eng") shouldBe false
	}

	test("missing: a streamed title with no tracks misses every language; a forced track doesn't count") {
		missingLanguages(SubtitlePrefs(listOf("eng", "fre"), "off"), emptyList()) shouldBe listOf("eng", "fre")
		missingLanguages(english, listOf(SubTrack(2, "eng", forced = true))) shouldBe listOf("eng")
		missingLanguages(english, listOf(SubTrack(2, "en"))) shouldBe emptyList()
	}

	test("menu: getting ready while Tentacle works, Get when nothing is on the way") {
		subtitleExtras(english, SubtitleStatus("running", emptySet(), percent = 40), emptyList(), null) shouldBe
			listOf(SubtitleExtra.Getting("eng", 40, null))
		subtitleExtras(english, SubtitleStatus("queued", emptySet(), ahead = 2), emptyList(), null) shouldBe
			listOf(SubtitleExtra.Getting("eng", null, 2))
		subtitleExtras(english, SubtitleStatus("done", emptySet()), emptyList(), null) shouldBe listOf(SubtitleExtra.Get("eng"))
		subtitleExtras(english, null, emptyList(), null) shouldBe listOf(SubtitleExtra.Get("eng"))
	}

	test("menu: Get another for the subtitle showing in one of the person's languages") {
		val tracks = listOf(SubTrack(3, "eng"))
		subtitleExtras(english, SubtitleStatus("done", setOf("eng")), tracks, tracks[0]) shouldBe listOf(SubtitleExtra.Another("eng"))
		subtitleExtras(english, null, tracks, null) shouldBe emptyList()
		subtitleExtras(english, null, listOf(SubTrack(3, "eng"), SubTrack(4, "eng", forced = true)), SubTrack(4, "eng", forced = true)) shouldBe emptyList()
	}

	test("menu: a language already arrived (listed as a track) gets no entry; no prefs, no entries") {
		subtitleExtras(english, SubtitleStatus("done", setOf("eng")), emptyList(), null, arrived = setOf("eng")) shouldBe emptyList()
		subtitleExtras(null, null, emptyList(), null) shouldBe emptyList()
		subtitleExtras(english, SubtitleStatus(SubtitleStatus.UNSUPPORTED, emptySet()), emptyList(), null) shouldBe emptyList()
	}

	test("arrived: the new full track of the first wanted language") {
		val before = listOf(SubTrack(2, "fre"))
		val after = listOf(SubTrack(2, "fre"), SubTrack(3, "eng", forced = true), SubTrack(4, "eng"), SubTrack(5, "spa"))
		arrivedTrack(listOf("eng"), before, after) shouldBe SubTrack(4, "eng")
		arrivedTrack(listOf("spa", "eng"), before, after) shouldBe SubTrack(5, "spa")
		arrivedTrack(listOf("fre"), before, after) shouldBe null
		arrivedTrack(listOf("eng"), before, before) shouldBe null
	}

	test("arrived: by language, also when Jellyfin numbered the files again") {
		// Movie.en.srt sorts before Movie.fr.srt: English takes French's old index
		arrivedTrack(listOf("eng"), listOf(SubTrack(3, "fre")), listOf(SubTrack(3, "eng"), SubTrack(4, "fre"))) shouldBe SubTrack(3, "eng")
	}

	test("reopen: the subtitle by language in the new answer's numbering") {
		val tracks = listOf(SubTrack(2, "eng", forced = true), SubTrack(3, "fre", external = true), SubTrack(4, "eng"), SubTrack(5, "eng", external = true))
		subtitleIndexFor(tracks, 4, "eng") shouldBe 4
		subtitleIndexFor(tracks, 3, "eng") shouldBe 5
		subtitleIndexFor(tracks, 9, "en") shouldBe 5
		subtitleIndexFor(tracks, 3, "fre") shouldBe 3
		subtitleIndexFor(tracks, 2, "spa") shouldBe null
		subtitleIndexFor(tracks + SubTrack(7, "eng", external = true, path = "/m/new.en.srt"), 4, "eng", "/m/new.en.srt") shouldBe 7
	}

	test("turns on by itself: always, asked, foreign sound; never over the person's own doing") {
		turnsOnByItself(english, "eng", "eng", emptySet(), showing = false, turnedOff = false) shouldBe true
		turnsOnByItself(english, "eng", "eng", emptySet(), showing = true, turnedOff = false) shouldBe false
		turnsOnByItself(english, "eng", "eng", emptySet(), showing = false, turnedOff = true) shouldBe false
		val off = english.copy(mode = "off")
		turnsOnByItself(off, "eng", "eng", emptySet(), showing = false, turnedOff = false) shouldBe false
		turnsOnByItself(off, "eng", "eng", setOf("en"), showing = false, turnedOff = true) shouldBe true
		turnsOnByItself(off, "eng", "eng", setOf("eng"), showing = true, turnedOff = false) shouldBe true
		val foreign = english.copy(mode = "foreign")
		turnsOnByItself(foreign, "eng", "jpn", emptySet(), showing = false, turnedOff = false) shouldBe true
		turnsOnByItself(foreign, "eng", "en", emptySet(), showing = false, turnedOff = false) shouldBe false
		turnsOnByItself(foreign, "eng", null, emptySet(), showing = false, turnedOff = false) shouldBe false
	}

	test("at start: the missing subtitle the person expects is announced") {
		expectsSubtitleAtStart(english, listOf("eng"), "eng") shouldBe "eng"
		expectsSubtitleAtStart(english.copy(mode = "off"), listOf("eng"), "eng") shouldBe null
		expectsSubtitleAtStart(english, emptyList(), "eng") shouldBe null
		expectsSubtitleAtStart(english, listOf("eng"), "eng", showing = true) shouldBe null
	}

	test("status reads: soon until queued, every 8 s while working, then stop") {
		nextStatusReadMs(null, 0) shouldBe 4_000L
		nextStatusReadMs(SubtitleStatus("none", emptySet()), 7) shouldBe 4_000L
		nextStatusReadMs(SubtitleStatus("none", emptySet()), 8) shouldBe null
		nextStatusReadMs(SubtitleStatus("running", emptySet()), 50) shouldBe 8_000L
		nextStatusReadMs(SubtitleStatus("done", emptySet()), 1) shouldBe null
		nextStatusReadMs(SubtitleStatus("failed", emptySet()), 1) shouldBe null
		nextStatusReadMs(SubtitleStatus(SubtitleStatus.UNSUPPORTED, emptySet()), 0) shouldBe null
	}
})
