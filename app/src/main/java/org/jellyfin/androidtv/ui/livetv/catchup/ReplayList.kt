package org.jellyfin.androidtv.ui.livetv.catchup

import android.content.Context
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.repository.CatchUpProgramme
import org.jellyfin.androidtv.data.repository.CatchUpRepository
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.browsing.v2.GuideAccent
import org.jellyfin.androidtv.ui.browsing.v2.GuideChipBackground
import org.jellyfin.androidtv.ui.browsing.v2.GuideChipStroke
import org.jellyfin.androidtv.ui.browsing.v2.GuideTextMuted
import org.jellyfin.androidtv.ui.shared.menu.OkKeyGate
import org.koin.java.KoinJavaComponent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

/** A line of the list: a day's heading, or a programme to play. */
private sealed class ReplayLine {
	data class Heading(val text: String) : ReplayLine()
	data class Programme(val programme: CatchUpProgramme, val time: String, val hint: String?) : ReplayLine()
}

private sealed class ReplayListState {
	data object Loading : ReplayListState()
	data class Failed(val text: String) : ReplayListState()
	data class Ready(val lines: List<ReplayLine>) : ReplayListState()
}

/**
 * "Replay earlier programmes" of a channel: what it aired that can still be played, by day (Today,
 * Yesterday, then the weekday and date), newest first, each line the time and the title. OK plays
 * it from its start. Looks like the app's one menu ([org.jellyfin.androidtv.ui.shared.menu.TvMenu]),
 * a little wider and scrolling.
 */
object ReplayList {
	fun show(
		activity: FragmentActivity,
		channelId: String,
		channelName: String?,
		onPick: (CatchUpProgramme) -> Unit,
	) {
		val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
		val repository = KoinJavaComponent.get<CatchUpRepository>(CatchUpRepository::class.java)
		var state by mutableStateOf<ReplayListState>(ReplayListState.Loading)
		val host = ComposeView(activity).apply {
			setViewTreeLifecycleOwner(activity)
			setViewTreeViewModelStoreOwner(activity)
			setViewTreeSavedStateRegistryOwner(activity)
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
			isFocusable = false
		}
		host.setContent {
			var open by remember { mutableStateOf(true) }
			if (open) {
				ReplayListDialog(
					title = channelName,
					state = state,
					onPick = { programme ->
						open = false
						host.post { content.removeView(host) }
						onPick(programme)
					},
					onDismiss = {
						open = false
						host.post { content.removeView(host) }
					},
				)
			}
		}
		content.addView(host, ViewGroup.LayoutParams(0, 0))

		activity.lifecycleScope.launch {
			val answer = repository.programmes(channelId)
			state = if (answer == null) ReplayListState.Failed(activity.getString(R.string.replay_list_failed))
			else ReplayListState.Ready(lines(activity, answer.programmes, answer.oldest))
		}
	}

	private fun lines(context: Context, programmes: List<CatchUpProgramme>, oldest: Long?): List<ReplayLine> {
		val zone = ZoneId.systemDefault()
		val now = System.currentTimeMillis() / 1000
		val timeFormat = android.text.format.DateFormat.getTimeFormat(context)
		val dayFormat = DateTimeFormatter.ofPattern("EEEE d MMMM")
		fun time(epochS: Long) = timeFormat.format(Date(epochS * 1000))
		val playable = programmes.filter { it.start > 0 && it.end > it.start }
		return CatchUpModel.groupByDay(playable, { CatchUpModel.epochSeconds(it.start) }, now, zone).flatMap { day ->
			val heading = when (day.kind) {
				CatchUpModel.DayKind.TODAY -> context.getString(R.string.replay_today)
				CatchUpModel.DayKind.YESTERDAY -> context.getString(R.string.replay_yesterday)
				CatchUpModel.DayKind.OTHER -> day.date.format(dayFormat)
			}
			listOf(ReplayLine.Heading(heading)) + day.items.map { programme ->
				val start = CatchUpModel.epochSeconds(programme.start)
				val hint = when {
					programme.now -> context.getString(R.string.replay_on_now)
					programme.partial && oldest != null -> context.getString(R.string.replay_from_time, time(CatchUpModel.epochSeconds(oldest)))
					else -> null
				}
				ReplayLine.Programme(programme, time(start), hint)
			}
		}
	}
}

@Composable
private fun ReplayListDialog(
	title: String?,
	state: ReplayListState,
	onPick: (CatchUpProgramme) -> Unit,
	onDismiss: () -> Unit,
) {
	val firstFocus = remember { FocusRequester() }
	val gate = remember { OkKeyGate() }

	Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
		val window = (LocalView.current.parent as? DialogWindowProvider)?.window
		SideEffect { window?.setDimAmount(0f) }
		Box(
			modifier = Modifier
				.fillMaxSize()
				.padding(end = 60.dp, top = 40.dp, bottom = 40.dp)
				.onPreviewKeyEvent { event ->
					val native = event.nativeKeyEvent
					gate.swallow(native.action, native.keyCode, native.repeatCount)
				},
			contentAlignment = Alignment.CenterEnd,
		) {
			Column(
				modifier = Modifier
					.width(360.dp)
					.heightIn(max = 460.dp)
					.clip(RoundedCornerShape(6.dp))
					.background(GuideChipBackground)
					.border(1.dp, GuideChipStroke, RoundedCornerShape(6.dp))
					.padding(vertical = 6.dp),
			) {
				Text(
					text = listOfNotNull(title, androidx.compose.ui.res.stringResource(R.string.replay_earlier)).joinToString(" · "),
					fontSize = 11.sp,
					color = GuideTextMuted,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					modifier = Modifier.padding(start = 15.dp, end = 15.dp, top = 4.dp, bottom = 4.dp),
				)
				when (state) {
					ReplayListState.Loading -> Message(androidx.compose.ui.res.stringResource(R.string.replay_loading))
					is ReplayListState.Failed -> Message(state.text)
					is ReplayListState.Ready -> {
						val firstIndex = state.lines.indexOfFirst { it is ReplayLine.Programme }
						if (firstIndex < 0) {
							Message(androidx.compose.ui.res.stringResource(R.string.replay_nothing_yet))
						} else {
							LazyColumn {
								items(state.lines) { line ->
									when (line) {
										is ReplayLine.Heading -> Text(
											text = line.text,
											fontSize = 12.sp,
											fontWeight = FontWeight.Medium,
											color = GuideAccent,
											modifier = Modifier.padding(start = 15.dp, end = 15.dp, top = 8.dp, bottom = 2.dp),
										)
										is ReplayLine.Programme -> ProgrammeRow(
											line = line,
											onClick = { onPick(line.programme) },
											modifier = if (line === state.lines[firstIndex]) Modifier.focusRequester(firstFocus) else Modifier,
										)
									}
								}
							}
							LaunchedEffect(state) { runCatching { firstFocus.requestFocus() } }
						}
					}
				}
			}
		}
	}
}

@Composable
private fun Message(text: String) {
	// Focusable, so Back reaches the dialog while it loads or says why not
	val interactionSource = remember { MutableInteractionSource() }
	val focus = remember { FocusRequester() }
	Box(
		modifier = Modifier
			.fillMaxWidth()
			.focusRequester(focus)
			.clickable(interactionSource = interactionSource, indication = null) {}
			.padding(horizontal = 15.dp, vertical = 10.dp),
	) {
		Text(text = text, fontSize = 14.sp, color = Color.White)
	}
	LaunchedEffect(text) { runCatching { focus.requestFocus() } }
}

@Composable
private fun ProgrammeRow(line: ReplayLine.Programme, onClick: () -> Unit, modifier: Modifier = Modifier) {
	val interactionSource = remember { MutableInteractionSource() }
	val isFocused by interactionSource.collectIsFocusedAsState()
	Box(
		modifier = modifier
			.fillMaxWidth()
			.padding(horizontal = 4.dp)
			.clip(RoundedCornerShape(3.dp))
			.background(if (isFocused) GuideAccent else Color.Transparent)
			.clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
			.padding(horizontal = 11.dp, vertical = 7.dp),
	) {
		Column {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Text(
					text = line.time,
					fontSize = 13.sp,
					color = if (isFocused) Color.White else GuideTextMuted,
					maxLines = 1,
					modifier = Modifier.width(72.dp),
				)
				Text(
					text = line.programme.title.ifBlank { "—" },
					fontSize = 15.sp,
					color = Color.White,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
				)
			}
			if (line.hint != null) {
				Text(
					text = line.hint,
					fontSize = 11.sp,
					color = if (isFocused) Color.White else GuideTextMuted,
					maxLines = 1,
					modifier = Modifier.padding(start = 72.dp),
				)
			}
		}
	}
}
