package org.jellyfin.androidtv.ui.playback

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/*
 * Subtitles Tentacle gets ready for the playing title (#251). A streamed title (a provider's
 * .strm) carries no subtitle tracks, so the player had no CC button. Tentacle's server already
 * gets each person's languages ready in the background when anyone presses play: from the file,
 * or fetched from a subtitle site and lined up with the sound (`/TentacleSubs/Status`). The
 * player now follows that: it shows what is being got ready, turns the subtitle on when it
 * arrives if the person's choice in Tentacle (Subtitles & skipping) says so, and offers "Get"
 * and "Subtitles wrong? Get another" in the CC menu. The decisions are pure functions here.
 */

/** The person's subtitle choice in Tentacle: languages (the first is theirs) and when to show them. */
data class SubtitlePrefs(
	val languages: List<String>,
	/** "off" (until they turn them on), "always", "foreign" (only when the sound isn't in their language). */
	val mode: String,
	/** Plain names Tentacle gives its language codes ("eng" -> "English"). */
	val names: Map<String, String> = emptyMap(),
) {
	fun name(language: String): String = names[languageKey(language)] ?: names[language] ?: language
}

/** Tentacle's `/TentacleSubs/Prefs` answer; null when it isn't Tentacle's (older plugin, error). */
fun tentacleSubtitlePrefs(json: String?): SubtitlePrefs? {
	val root = runCatching { Json.parseToJsonElement(json ?: return null).jsonObject }.getOrNull() ?: return null
	val languages = (root["subtitle_languages"] as? JsonArray)
		?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) } ?: return null
	val mode = (root["subtitle_mode"] as? JsonPrimitive)?.content ?: return null
	val names = (root["languages"] as? JsonArray).orEmpty().mapNotNull { entry ->
		val o = entry as? JsonObject ?: return@mapNotNull null
		val code = (o["code"] as? JsonPrimitive)?.content ?: return@mapNotNull null
		val name = (o["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
		(languageKey(code) ?: code) to name
	}.toMap()
	return SubtitlePrefs(languages, mode, names)
}

/** Where Tentacle is with a title's subtitles (`/TentacleSubs/Status/{id}`). */
data class SubtitleStatus(
	/** "none", "queued", "running", "done", "failed". */
	val state: String,
	/** Languages Tentacle has a subtitle file of for the title. */
	val languages: Set<String>,
	val percent: Int? = null,
	val secondsLeft: Int? = null,
	/** Titles before it in line, while queued. */
	val ahead: Int? = null,
) {
	val working: Boolean get() = state == "queued" || state == "running"

	/** The plugin has no subtitle routes (older than this app): offer nothing of Tentacle's. */
	val unsupported: Boolean get() = state == UNSUPPORTED

	companion object {
		const val UNSUPPORTED = "unsupported"
	}
}

fun tentacleSubtitleStatus(json: String?): SubtitleStatus? {
	val root = runCatching { Json.parseToJsonElement(json ?: return null).jsonObject }.getOrNull() ?: return null
	val state = (root["state"] as? JsonPrimitive)?.content ?: return null
	val languages = (root["files"] as? JsonArray).orEmpty().mapNotNull { f ->
		val o = f as? JsonObject ?: return@mapNotNull null
		if ((o["forced"] as? JsonPrimitive)?.content == "true") return@mapNotNull null
		languageKey((o["language"] as? JsonPrimitive)?.content)
	}.toSet()
	fun int(key: String) = (root[key] as? JsonPrimitive)?.intOrNull
	return SubtitleStatus(state, languages, int("percent"), int("seconds_left"), int("ahead"))
}

// ISO 639-2 has two codes for some languages (B and T) and files carry 639-1 too.
private val LANGUAGE_ALIASES = mapOf(
	"en" to "eng", "fr" to "fre", "fra" to "fre", "es" to "spa", "de" to "ger", "deu" to "ger",
	"it" to "ita", "pt" to "por", "nl" to "dut", "nld" to "dut", "ru" to "rus", "uk" to "ukr",
	"pl" to "pol", "cs" to "cze", "ces" to "cze", "sk" to "slo", "slk" to "slo", "hu" to "hun",
	"ro" to "rum", "ron" to "rum", "bg" to "bul", "el" to "gre", "ell" to "gre", "tr" to "tur",
	"ar" to "ara", "he" to "heb", "fa" to "per", "fas" to "per", "hi" to "hin", "zh" to "chi",
	"zho" to "chi", "ja" to "jpn", "ko" to "kor", "sv" to "swe", "no" to "nor", "nb" to "nor", "nob" to "nor",
	"nn" to "nor", "nno" to "nor",
	"da" to "dan", "fi" to "fin", "is" to "ice", "isl" to "ice", "hr" to "hrv", "sr" to "srp",
	"sl" to "slv", "lt" to "lit", "lv" to "lav", "et" to "est", "sq" to "alb", "sqi" to "alb",
	"mk" to "mac", "mkd" to "mac", "hy" to "arm", "hye" to "arm", "ka" to "geo", "kat" to "geo",
	"ms" to "may", "msa" to "may", "id" to "ind", "th" to "tha", "vi" to "vie", "cy" to "wel",
	"cym" to "wel", "eu" to "baq", "eus" to "baq", "ca" to "cat", "gl" to "glg",
)

/** One code per language ("fra", "fr" and "fre" are all "fre"); null for none or "und". */
fun languageKey(code: String?): String? {
	val c = code?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_')
	if (c.isNullOrEmpty() || c == "und" || c == "unk" || c == "mul" || c == "zxx") return null
	return LANGUAGE_ALIASES[c] ?: c
}

fun sameLanguage(a: String?, b: String?): Boolean = languageKey(a).let { it != null && it == languageKey(b) }

/** A subtitle track of the playing source, as far as these decisions need it. */
data class SubTrack(
	val index: Int,
	val language: String?,
	val forced: Boolean = false,
	val external: Boolean = false,
	val path: String? = null,
)

/**
 * The subtitle to open in [language], in the numbering of the source the server just answered
 * with ([tracks]): [requested] when it is a full track in that language, else its full file beside
 * the title, else any full track in it. [path]: the file wanted (a new one beside an old one in the
 * same language, "Get another") comes first. Indexes from another answer can't be trusted: the item
 * and PlaybackInfo number streams on their own, and a new file can move the others. Null: none.
 */
fun subtitleIndexFor(tracks: List<SubTrack>, requested: Int, language: String, path: String? = null): Int? {
	val full = tracks.filter { !it.forced && sameLanguage(it.language, language) }
	return (full.firstOrNull { path != null && it.path == path } ?: full.firstOrNull { it.index == requested }
		?: full.firstOrNull { it.external } ?: full.firstOrNull())?.index
}

/** The person's languages the source has no full (not forced-only) subtitle in, in their order. */
fun missingLanguages(prefs: SubtitlePrefs, tracks: List<SubTrack>): List<String> =
	prefs.languages.filter { lang -> tracks.none { !it.forced && sameLanguage(it.language, lang) } }.distinctBy(::languageKey)

/** An entry Tentacle adds to the CC menu after the source's own tracks. */
sealed interface SubtitleExtra {
	val language: String

	/** Tentacle is getting it ready; it shows up (and turns on, when asked) by itself. */
	data class Getting(override val language: String, val percent: Int?, val ahead: Int?) : SubtitleExtra

	/** Not there and nothing on the way: ask Tentacle to find it now. */
	data class Get(override val language: String) : SubtitleExtra

	/** The subtitle showing is wrong (another cut, out of sync): the next one from the site. */
	data class Another(override val language: String) : SubtitleExtra
}

/**
 * Tentacle's entries for the CC menu: per missing language "getting ready" or "Get", then
 * "Subtitles wrong? Get another" for the subtitle showing when it is in one of the person's
 * languages. [arrived]: languages Tentacle has a file of that the player hasn't loaded yet (they
 * are listed as tracks by the caller, so they get no entry here).
 */
fun subtitleExtras(
	prefs: SubtitlePrefs?,
	status: SubtitleStatus?,
	tracks: List<SubTrack>,
	selected: SubTrack?,
	arrived: Set<String> = emptySet(),
): List<SubtitleExtra> {
	if (prefs == null || status?.unsupported == true) return emptyList()
	val out = mutableListOf<SubtitleExtra>()
	for (lang in missingLanguages(prefs, tracks)) {
		if (languageKey(lang) in arrived.mapNotNull(::languageKey)) continue
		out += if (status?.working == true) SubtitleExtra.Getting(lang, status.percent, status.ahead) else SubtitleExtra.Get(lang)
	}
	if (selected != null && !selected.forced) {
		prefs.languages.firstOrNull { sameLanguage(it, selected.language) }?.let { out += SubtitleExtra.Another(it) }
	}
	return out
}

/**
 * The subtitle Tentacle added since the source was opened, for one of [wanted] (languages, in the
 * person's order): the first full track in [after] (the title as the server lists it now) of the
 * first wanted language the open source ([before]) has no full track of. By language, never by
 * index: Jellyfin numbers files beside the title in the order it finds them, so a new file can
 * move the others. Null when none arrived.
 */
fun arrivedTrack(wanted: List<String>, before: List<SubTrack>, after: List<SubTrack>): SubTrack? =
	wanted.filter { lang -> before.none { !it.forced && sameLanguage(it.language, lang) } }
		.firstNotNullOfOrNull { lang -> after.firstOrNull { !it.forced && sameLanguage(it.language, lang) } }

/**
 * Whether a subtitle in [language] that just became ready is turned on by itself: always when
 * the person picked it while it was getting ready ([asked]). Otherwise never over their own doing
 * in this play ([turnedOff]: they picked None; [showing]: a full subtitle is on), and by their Tentacle choice:
 * always, or only when the sound ([audioLanguage]) isn't in their first language.
 */
fun turnsOnByItself(
	prefs: SubtitlePrefs,
	language: String,
	audioLanguage: String?,
	asked: Set<String>,
	showing: Boolean,
	turnedOff: Boolean,
): Boolean {
	if (asked.any { sameLanguage(it, language) }) return true
	if (showing || turnedOff) return false
	return when (prefs.mode) {
		"always" -> true
		"foreign" -> {
			val own = prefs.languages.firstOrNull()
			languageKey(audioLanguage) != null && !sameLanguage(audioLanguage, own) && sameLanguage(language, own)
		}
		else -> false
	}
}

/**
 * Whether the person expects a subtitle at start ([turnsOnByItself] with nothing done yet, no
 * subtitle [showing]): then a missing one Tentacle is getting ready is announced once ("Getting
 * English subtitles ready…").
 */
fun expectsSubtitleAtStart(prefs: SubtitlePrefs, missing: List<String>, audioLanguage: String?, showing: Boolean = false): String? =
	missing.firstOrNull { turnsOnByItself(prefs, it, audioLanguage, emptySet(), showing = showing, turnedOff = false) }

/** How long until the next status read: soon while it isn't queued yet, then every few seconds. */
fun nextStatusReadMs(status: SubtitleStatus?, reads: Int): Long? = when {
	status == null || status.state == "none" -> if (reads < 8) 4_000L else null
	status.working -> 8_000L
	else -> null
}
