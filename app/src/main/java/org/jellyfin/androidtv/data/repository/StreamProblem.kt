package org.jellyfin.androidtv.data.repository

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Why a Tentacle stream (film, episode) can't open, from `/Tentacle/StreamProblem?itemId=`:
 * reason is one of expired, account, unavailable, busy, unreachable; [title] and [text] are
 * already worded for this person by the server (family words never name the provider).
 */
@Serializable
data class StreamProblem(
	val reason: String = "",
	val title: String = "",
	val text: String = "",
)

@Serializable
private data class StreamProblemAnswer(val problem: StreamProblem? = null)

private val streamProblemJson = Json {
	ignoreUnknownKeys = true
	isLenient = true
	coerceInputValues = true
}

/** The server's answer; null when it knows nothing, failed, or is an older server without the route. */
fun parseStreamProblem(code: Int, body: String?): StreamProblem? {
	if (code !in 200..299) return null
	val problem = runCatching { streamProblemJson.decodeFromString<StreamProblemAnswer>(body.orEmpty()) }
		.getOrNull()?.problem ?: return null
	return problem.takeIf { it.title.isNotBlank() || it.text.isNotBlank() }
}

/** What the TV shows: "Title. Text" (title alone or text alone when only one is given). */
fun streamProblemNotice(problem: StreamProblem?): String? {
	problem ?: return null
	val title = problem.title.trim().trimEnd('.')
	val text = problem.text.trim()
	return when {
		title.isEmpty() && text.isEmpty() -> null
		title.isEmpty() -> text
		text.isEmpty() -> title
		else -> "$title. $text"
	}
}
