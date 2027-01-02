package org.jellyfin.androidtv.ui.browsing.v2

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import org.jellyfin.androidtv.ui.composable.requestFocusSettled

/** The card or row a person was on in one part of the Recordings screen, and where it stood. */
data class RecordingsPlace(val id: String, val index: Int)

/** What to focus in [ids]: the one the person was on, else the one now in its place (it went), else the first. */
fun placeToFocus(ids: List<String>, place: RecordingsPlace?): String? = when {
	ids.isEmpty() -> null
	place == null -> ids.first()
	place.id in ids -> place.id
	else -> ids[place.index.coerceIn(ids.indices)]
}

/** Whether the card that has the focus is one that just went: it was in [before] and isn't in [now]. */
fun focusedCardWent(before: List<String>, now: List<String>, focused: String?, hasFocus: Boolean): Boolean =
	hasFocus && focused != null && focused in before && focused !in now

private class Shown(var ids: List<String>) {
	var went = 0
	var next: String? = null
}

/**
 * The focused card goes (deleted, watched, cancelled): the focus goes to [next], not to the top bar,
 * where it lands by itself. Only when the card that went had the focus ([hasFocus]): a list that
 * changes by itself never takes it. [focused] is the card last focused, [show] brings one into view.
 */
@Composable
fun FocusNextWhenGone(
	ids: List<String>,
	focused: () -> String?,
	hasFocus: () -> Boolean,
	next: () -> String?,
	requester: (String) -> FocusRequester?,
	show: suspend (String) -> Unit = {},
) {
	val shown = remember { Shown(ids) }
	// While composing: a moment later the focus has moved and another card may be the last one focused
	remember(ids) {
		if (focusedCardWent(shown.ids, ids, focused(), hasFocus())) {
			shown.next = next()
			shown.went++
		}
		shown.ids = ids
	}
	LaunchedEffect(shown.went) {
		val card = shown.next ?: return@LaunchedEffect
		shown.next = null
		show(card)
		requester(card)?.requestFocusSettled(isFocused = { hasFocus() && focused() == card })
	}
}
