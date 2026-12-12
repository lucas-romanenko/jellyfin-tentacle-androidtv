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
 * Each person's Skip intro / Skip credits choice, set once in Tentacle (Subtitles & skipping) and
 * followed on every device: Tentacle's `skip_intro` / `skip_credits` ("button", "auto", "off") as
 * this app's segment actions. [own]: the types the person set themselves (Tentacle's `own`); the
 * others are the household's starting point.
 */
data class TentacleSkipChoice(
	val actions: Map<MediaSegmentType, MediaSegmentAction>,
	val own: Set<MediaSegmentType>,
)

private val SKIP_KEYS = listOf(MediaSegmentType.INTRO to "skip_intro", MediaSegmentType.OUTRO to "skip_credits")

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
	val actions = SKIP_KEYS.associate { (type, key) -> type to (action(key) ?: return null) }
	val own = root["own"] as? JsonObject
	val owned = SKIP_KEYS.filter { (_, key) ->
		own == null || (own[key] as? JsonPrimitive)?.content == "true"
	}.map { it.first }.toSet()
	return TentacleSkipChoice(actions, owned)
}

/** What the device holds before anyone touched it ([org.jellyfin.androidtv.preference.UserPreferences.mediaSegmentActions]). */
private val DEVICE_START = MediaSegmentAction.ASK_TO_SKIP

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
	type in choice.own || held == null || held == DEVICE_START || held == followed[type]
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
