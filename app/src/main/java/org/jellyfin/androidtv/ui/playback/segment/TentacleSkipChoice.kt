package org.jellyfin.androidtv.ui.playback.segment

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.jellyfin.sdk.model.api.MediaSegmentType

/**
 * Each person's Skip intro / Skip credits / Skip commercial choice, set once in Tentacle (Subtitles
 * & skipping) and followed on every device: Tentacle's `skip_intro` / `skip_credits` / `skip_ads`
 * ("button", "auto", "off") as this app's segment actions. `skip_ads` is for the ad breaks Tentacle
 * finds in Live TV recordings (Commercial segments); an older Tentacle sends none and the device's
 * own Commercial setting stays. [own]: the types the person set themselves (Tentacle's `own`); the
 * others are the household's starting point.
 */
data class TentacleSkipChoice(
	val actions: Map<MediaSegmentType, MediaSegmentAction>,
	val own: Set<MediaSegmentType>,
)

private val SKIP_KEYS = listOf(MediaSegmentType.INTRO to "skip_intro", MediaSegmentType.OUTRO to "skip_credits")

/** Keys an older Tentacle doesn't send: taken when present, never required. */
private val OPTIONAL_SKIP_KEYS = listOf(MediaSegmentType.COMMERCIAL to "skip_ads")

/**
 * Tentacle's answer as a [TentacleSkipChoice]. Null when the answer isn't Tentacle's (an older
 * plugin, an error): then the device's own setting stays. An answer without `own` counts as the
 * person's own choice.
 */
fun tentacleSkipChoice(json: String?): TentacleSkipChoice? {
	val root = runCatching { Json.parseToJsonElement(json ?: return null).jsonObject }.getOrNull() ?: return null
	fun action(key: String): MediaSegmentAction? = when ((root[key] as? JsonPrimitive)?.content) {
		"button" -> MediaSegmentAction.ASK_TO_SKIP
		"auto" -> MediaSegmentAction.SKIP
		"off" -> MediaSegmentAction.NOTHING
		else -> null
	}
	val actions = SKIP_KEYS.associate { (type, key) -> type to (action(key) ?: return null) } +
		OPTIONAL_SKIP_KEYS.mapNotNull { (type, key) -> action(key)?.let { type to it } }
	val own = root["own"] as? JsonObject
	val owned = (SKIP_KEYS + OPTIONAL_SKIP_KEYS).filter { (type, key) ->
		type in actions && (own == null || (own[key] as? JsonPrimitive)?.content == "true")
	}.map { it.first }.toSet()
	return TentacleSkipChoice(actions, owned)
}

/**
 * What the device holds before anyone touched it ([org.jellyfin.androidtv.preference.UserPreferences.mediaSegmentActions]):
 * a Skip button for intros and credits, nothing for commercials.
 */
private fun deviceStart(type: MediaSegmentType) =
	if (type == MediaSegmentType.COMMERCIAL) MediaSegmentAction.NOTHING else MediaSegmentAction.ASK_TO_SKIP

/**
 * The actions this device takes from [choice] (#255). The person's own choice always. The
 * household's starting point only where the device holds its start value or what it followed
 * before ([followed]): a value set by hand on this TV (its skip setting, before the setting moved
 * to Tentacle) stays until the person chooses in Tentacle.
 */
fun skipActionsToFollow(
	choice: TentacleSkipChoice,
	device: Map<MediaSegmentType, MediaSegmentAction>,
	followed: Map<MediaSegmentType, MediaSegmentAction>,
): Map<MediaSegmentType, MediaSegmentAction> = choice.actions.filter { (type, _) ->
	val held = device[type]
	type in choice.own || held == null || held == deviceStart(type) || held == followed[type]
}

/** Apply the person's choice to this device (the app's own setting follows it). */
fun MediaSegmentRepository.follow(choice: TentacleSkipChoice?) {
	choice ?: return
	val types = choice.actions.keys
	val device = types.associateWith { getDefaultSegmentTypeAction(it) }
	val followed = types.mapNotNull { type -> getFollowedSegmentTypeAction(type)?.let { type to it } }.toMap()
	skipActionsToFollow(choice, device, followed).forEach { (type, action) ->
		if (device[type] != action) setDefaultSegmentTypeAction(type, action)
		if (followed[type] != action) setFollowedSegmentTypeAction(type, action)
	}
}

/**
 * How long play start waits for the skip choice once the segments are in: a busy Tentacle answers
 * in up to 3 s, and play start must not wait for it (#255).
 */
const val SKIP_CHOICE_WAIT_MS = 400L

/**
 * The answer if it comes within [waitMs]; otherwise null (this play keeps the device's last
 * choice) and the answer goes to [late] when it comes, for the next play.
 */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun <T> Deferred<T?>.forPlayStart(waitMs: Long, late: (T?) -> Unit): T? {
	withTimeoutOrNull(waitMs) { await() }?.let { return it }
	if (isCompleted) return runCatching { getCompleted() }.getOrNull()
	invokeOnCompletion { cause -> if (cause == null) late(runCatching { getCompleted() }.getOrNull()) }
	return null
}
