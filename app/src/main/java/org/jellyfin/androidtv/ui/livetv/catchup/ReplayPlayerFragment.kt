package org.jellyfin.androidtv.ui.livetv.catchup

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.repository.CatchUpRepository
import org.jellyfin.androidtv.data.repository.CatchUpReplay
import org.jellyfin.androidtv.data.repository.detailOf
import org.jellyfin.androidtv.data.repository.multiViewJson
import org.jellyfin.androidtv.ui.InteractionTrackerViewModel
import org.jellyfin.androidtv.ui.KeepAwakeWhilePlaying
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.browsing.v2.GuideAccent
import org.jellyfin.androidtv.ui.browsing.v2.GuideTextMuted
import org.jellyfin.androidtv.ui.livetv.TvManager
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.PlaybackLauncher
import org.jellyfin.androidtv.ui.shared.menu.TvMenuAction
import org.jellyfin.androidtv.ui.shared.menu.TvMenus
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.androidtv.util.apiclient.Response
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import timber.log.Timber
import java.util.Date
import androidx.compose.ui.graphics.Color as ComposeColor

/**
 * A replay of a programme a channel aired (server #867), full screen: Tentacle's MPEG-TS from a
 * minute of the programme, played with its own ExoPlayer like multi-view. The bar shows the
 * programme from start to end, where the replay is, and the live edge while it's still on.
 *
 * Left / Right move a target a minute per press (held: faster), shown on the bar; a second after
 * the last press the replay opens again there (the server reads replays by the minute, and a new
 * read replaces the old one). Play/pause pauses; after a minute paused it opens again at the paused
 * minute on resume, since the server's read can't wait for ever. OK (or Menu): Pause, Play from the
 * start, Watch live (while it's on). Back leaves.
 */
class ReplayPlayerFragment : Fragment() {
	companion object {
		const val ARG_CHANNEL = "Channel"
		const val ARG_START = "Start"
		const val ARG_END = "End"
		const val ARG_TITLE = "Title"
		private const val KEY_REPLAY = "Replay"
		private const val KEY_POSITION = "Position"
		private const val SEEK_SETTLE_MS = 1_000L
		private const val SEEK_REPEAT_MS = 200L
		private const val OVERLAY_MS = 5_000L
		private const val PAUSE_REOPEN_MS = 60_000L
		private const val BUSY_RETRY_MS = 3_000L

		/** How often a busy answer (503) is asked again, while the provider gives a connection back. */
		private const val BUSY_RETRIES = 3

		/** As the repository's replay start: a new read waits for the provider's first answer too. */
		private const val READ_TIMEOUT_MS = 30_000
	}

	private val repository: CatchUpRepository by inject()
	private val navigationRepository: NavigationRepository by inject()
	private val playbackHelper: PlaybackHelper by inject()
	private val playbackLauncher: PlaybackLauncher by inject()
	private val api: ApiClient by inject()
	private val interactionTracker: InteractionTrackerViewModel by activityViewModel()
	private val keepAwake = KeepAwakeWhilePlaying { interactionTracker.addLifecycleLock(lifecycle) }

	private lateinit var channelId: String
	private var title = ""
	// The programme (epoch s); the server's answer replaces the guide's when it differs
	private var start = 0L
	private var end = 0L
	private var oldest: Long? = null
	private var replay: CatchUpReplay? = null

	private var player: ExoPlayer? = null
	private var playerView: PlayerView? = null
	// Where the open read started (epoch s); the replay's place is this plus the player's position
	private var openedAt = 0L
	private var played = false
	private var busyRetries = 0
	private var errorRetried = false
	private var starting: Job? = null
	private var ticker: Job? = null

	private var paused = false
	private var pausedAt = 0L
	private var pausedSince = 0L

	private var seekSteps = 0
	private var seekBase = 0L
	private var seekTarget: Long? = null
	private var lastSeekKey = 0L
	private var lastKey = 0L

	private val handler = Handler(Looper.getMainLooper())
	private val ui = mutableStateOf(ReplayUi())

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val args = requireArguments()
		channelId = args.getString(ARG_CHANNEL).orEmpty()
		title = args.getString(ARG_TITLE).orEmpty()
		start = CatchUpModel.epochSeconds(args.getLong(ARG_START))
		end = CatchUpModel.epochSeconds(args.getLong(ARG_END))
		savedInstanceState?.getString(KEY_REPLAY)?.let { saved ->
			runCatching { multiViewJson.decodeFromString<CatchUpReplay>(saved) }.getOrNull()?.let(::useReplay)
		}
		savedInstanceState?.getLong(KEY_POSITION)?.takeIf { it > 0 }?.let { pausedAt = it }
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		replay?.let { outState.putString(KEY_REPLAY, multiViewJson.encodeToString(CatchUpReplay.serializer(), it)) }
		outState.putLong(KEY_POSITION, currentPosition())
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
		val context = requireContext()
		val root = object : FrameLayout(context) {
			override fun dispatchKeyEvent(event: KeyEvent): Boolean =
				if (onKey(event)) true else super.dispatchKeyEvent(event)
		}.apply {
			setBackgroundColor(Color.BLACK)
			isFocusable = true
			isFocusableInTouchMode = true
		}
		playerView = PlayerView(context).apply {
			layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
			useController = false
			resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
			setShutterBackgroundColor(Color.BLACK)
		}.also(root::addView)
		root.addView(ComposeView(context).apply {
			setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
			setContent { ReplayOverlay(ui.value) }
		})
		root.requestFocus()
		lastKey = SystemClock.uptimeMillis()
		return root
	}

	override fun onStart() {
		super.onStart()
		ticker = lifecycleScope.launch {
			while (isActive) {
				refreshUi()
				delay(500)
			}
		}
		if (replay == null) startReplay()
		else open(if (pausedAt > 0) pausedAt else start)
	}

	override fun onStop() {
		super.onStop()
		ticker?.cancel()
		starting?.cancel()
		handler.removeCallbacksAndMessages(null)
		// Back to the front: open again where it was
		if (played) pausedAt = currentPosition()
		releasePlayer()
	}

	override fun onDestroyView() {
		super.onDestroyView()
		playerView = null
	}

	// ── Starting and opening ─────────────────────────────────────────────────────────

	private fun useReplay(answer: CatchUpReplay) {
		replay = answer
		if (answer.start > 0) start = CatchUpModel.epochSeconds(answer.start)
		if (answer.end > 0) end = CatchUpModel.epochSeconds(answer.end)
		oldest = answer.oldest?.takeIf { it > 0 }?.let(CatchUpModel::epochSeconds)
		answer.title?.takeIf { it.isNotBlank() }?.let { title = it }
	}

	private fun startReplay() {
		show(loading = true)
		starting = lifecycleScope.launch {
			var answer = repository.start(channelId, start, end, title)
			// Straight from the channel live: its connection may take a moment to go back
			while (answer.status == 503 && busyRetries < BUSY_RETRIES) {
				busyRetries++
				delay(BUSY_RETRY_MS)
				answer = repository.start(channelId, start, end, title)
			}
			val ok = answer.replay
			if (ok == null) {
				fail(answer.error ?: getString(if (answer.unreachable) R.string.replay_unreachable else R.string.replay_failed))
				return@launch
			}
			useReplay(ok)
			val first = ok.at?.takeIf { it > 0 }?.let(CatchUpModel::epochSeconds) ?: start
			open(if (pausedAt > 0) pausedAt else first)
		}
	}

	/** Opens the replay at [at] (epoch s): a new read, which replaces the old one on the server. */
	@OptIn(UnstableApi::class)
	private fun open(at: Long) {
		val id = replay?.id ?: return
		val view = playerView ?: return
		releasePlayer()
		val now = nowS()
		openedAt = CatchUpModel.openedAt(at, start, oldest, now)
		paused = false
		pausedAt = 0
		played = false
		show(loading = true, message = null)
		val exo = ExoPlayer.Builder(requireContext())
			.setMediaSourceFactory(DefaultMediaSourceFactory(
				DefaultHttpDataSource.Factory().setConnectTimeoutMs(READ_TIMEOUT_MS).setReadTimeoutMs(READ_TIMEOUT_MS),
				DefaultExtractorsFactory(),
			))
			.build()
		exo.addListener(object : Player.Listener {
			override fun onPlaybackStateChanged(state: Int) {
				if (state == Player.STATE_READY) {
					played = true
					busyRetries = 0
					errorRetried = false
					show(loading = false)
				}
				if (state == Player.STATE_ENDED) onEnded()
			}

			override fun onPlayerError(error: PlaybackException) = onError(error)
		})
		exo.addListener(keepAwake)
		exo.setMediaItem(MediaItem.Builder().setUri(repository.streamUrl(id, openedAt)).setMimeType(MimeTypes.VIDEO_MP2T).build())
		exo.playWhenReady = true
		exo.prepare()
		view.player = exo
		player = exo
		refreshUi()
	}

	private fun releasePlayer() {
		player?.release()
		player = null
		keepAwake.release()
	}

	private fun onEnded() {
		val position = currentPosition()
		val reason = CatchUpModel.endReason(position, start, end, nowS())
		if (CatchUpModel.goesOn(reason, openedAt, position)) {
			// The provider dropped the read: on from there. When a recording took the connection
			// the server refuses the new read and says so (onError).
			Timber.i("Replay read ended early after ${position - openedAt} s, opening it again there")
			open(position)
			return
		}
		pausedAt = position
		releasePlayer()
		val text = when (reason) {
			CatchUpModel.EndReason.FINISHED -> R.string.replay_finished
			CatchUpModel.EndReason.CAUGHT_UP -> R.string.replay_caught_up
			CatchUpModel.EndReason.STOPPED -> R.string.replay_ended
		}
		show(loading = false, message = getString(text), ended = true)
	}

	@OptIn(UnstableApi::class)
	private fun onError(error: PlaybackException) {
		val http = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
		Timber.w(error, "Replay stopped: ${error.errorCodeName} ${http?.responseCode}")
		val position = if (played) currentPosition() else openedAt
		releasePlayer()
		if (http != null) {
			if (http.responseCode == 503 && busyRetries < BUSY_RETRIES) {
				busyRetries++
				retryAt(position)
				return
			}
			val detail = detailOf(String(http.responseBody, Charsets.UTF_8))
			pausedAt = position
			show(loading = false, message = detail ?: getString(R.string.replay_failed), ended = true)
			return
		}
		// A network hiccup: once more from where it was
		if (!errorRetried) {
			errorRetried = true
			retryAt(position)
			return
		}
		pausedAt = position
		show(loading = false, message = getString(R.string.replay_failed), ended = true)
	}

	private fun retryAt(position: Long) {
		show(loading = true)
		handler.postDelayed({ if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) open(position) }, BUSY_RETRY_MS)
	}

	private fun fail(text: String) {
		show(loading = false, message = text, ended = true)
	}

	// ── Keys ─────────────────────────────────────────────────────────────────────────

	private fun onKey(event: KeyEvent): Boolean {
		val down = event.action == KeyEvent.ACTION_DOWN
		if (down) noteKey()
		when (event.keyCode) {
			KeyEvent.KEYCODE_BACK -> {
				if (!down) leave()
				return true
			}
			KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
			KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
				if (down) {
					val forward = event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
					val now = SystemClock.uptimeMillis()
					// Held: a minute every 200 ms, not one per key repeat
					if (event.repeatCount == 0 || now - lastSeekKey >= SEEK_REPEAT_MS) {
						lastSeekKey = now
						step(if (forward) 1 else -1)
					}
				}
				return true
			}
			KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
				if (!down) {
					if (ui.value.ended && CatchUpModel.isOnNow(start, end, nowS()) &&
						CatchUpModel.endReason(pausedAt, start, end, nowS()) == CatchUpModel.EndReason.CAUGHT_UP
					) watchLive()
					else openMenu()
				}
				return true
			}
			KeyEvent.KEYCODE_MENU -> {
				if (!down) openMenu()
				return true
			}
			KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
				if (!down) {
					when {
						event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY -> resume()
						event.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE -> pause()
						paused || ui.value.ended -> resume()
						else -> pause()
					}
				}
				return true
			}
			KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> return true
		}
		return false
	}

	private fun noteKey() {
		lastKey = SystemClock.uptimeMillis()
		refreshUi()
	}

	private fun step(direction: Int) {
		if (replay == null) return
		if (seekTarget == null) {
			seekBase = currentPosition()
			seekSteps = 0
		}
		seekSteps += direction
		seekTarget = CatchUpModel.seekTarget(seekBase, seekSteps, start, end, oldest, nowS())
		handler.removeCallbacks(commitSeek)
		handler.postDelayed(commitSeek, SEEK_SETTLE_MS)
		refreshUi()
	}

	private val commitSeek = Runnable {
		val target = seekTarget ?: return@Runnable
		seekTarget = null
		seekSteps = 0
		if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@Runnable
		// Already playing that minute: nothing to do
		if (player != null && !paused && CatchUpModel.floorMinute(currentPosition()) == target) {
			refreshUi()
			return@Runnable
		}
		open(target)
	}

	private fun pause() {
		val exo = player ?: return
		if (paused) return
		exo.pause()
		paused = true
		pausedAt = currentPosition()
		pausedSince = SystemClock.uptimeMillis()
		refreshUi()
	}

	private fun resume() {
		val exo = player
		when {
			replay == null -> startReplay()
			exo == null || ui.value.ended -> open(if (pausedAt > 0) pausedAt else start)
			!paused -> Unit
			SystemClock.uptimeMillis() - pausedSince > PAUSE_REOPEN_MS -> open(pausedAt)
			else -> {
				paused = false
				exo.play()
				refreshUi()
			}
		}
	}

	private fun openMenu() {
		val activity = activity ?: return
		val onNow = CatchUpModel.isOnNow(start, end, nowS())
		val actions = buildList {
			if (replay != null && player != null && !ui.value.ended) {
				if (paused) add(TvMenuAction(getString(R.string.replay_play)) { resume() })
				else add(TvMenuAction(getString(R.string.replay_pause)) { pause() })
			} else if (replay != null || ui.value.ended) {
				add(TvMenuAction(getString(R.string.replay_play)) { resume() })
			}
			add(TvMenuAction(getString(R.string.replay_play_from_start)) {
				if (replay == null) startReplay() else open(start)
			})
			if (onNow) add(TvMenuAction(getString(R.string.replay_watch_live)) { watchLive() })
		}
		TvMenus.show(activity, title, actions)
	}

	// ── Leaving ──────────────────────────────────────────────────────────────────────

	private fun leave() {
		releasePlayer()
		navigationRepository.goBack()
	}

	/** The channel live, in the normal player, in this screen's place (Back from it goes where Back from here would). */
	private fun watchLive() {
		val id = channelId.toUUIDOrNull() ?: return
		val context = requireContext()
		// A start still on its way must not open the replay behind the live player
		starting?.cancel()
		handler.removeCallbacksAndMessages(null)
		releasePlayer()
		show(loading = true, message = null)
		TvManager.setLastLiveTvChannel(id)
		lifecycleScope.launch {
			val channel = runCatching {
				withContext(Dispatchers.IO) { api.userLibraryApi.getItem(id).content }
			}.getOrNull()
			if (channel == null) {
				fail(getString(R.string.msg_cannot_play))
				return@launch
			}
			playbackHelper.getItemsToPlay(context, channel, false, false, object : Response<List<BaseItemDto>>(lifecycle) {
				override fun onResponse(response: List<BaseItemDto>) {
					if (!isActive) return
					playbackLauncher.launch(context, response, replace = true)
				}

				override fun onError(exception: Exception) {
					if (isActive) fail(getString(R.string.msg_cannot_play))
				}
			})
		}
	}

	// ── What the overlay shows ───────────────────────────────────────────────────────

	private fun nowS() = System.currentTimeMillis() / 1000

	private fun currentPosition(): Long {
		if (paused || player == null) return if (pausedAt > 0) pausedAt else openedAt.takeIf { it > 0 } ?: start
		return CatchUpModel.position(openedAt, player?.currentPosition ?: 0L)
	}

	private fun show(loading: Boolean? = null, message: String? = ui.value.message, ended: Boolean = false) {
		ui.value = ui.value.copy(loading = loading ?: ui.value.loading, message = message, ended = ended)
		refreshUi()
	}

	private fun refreshUi() {
		val context = context ?: return
		val now = nowS()
		val position = currentPosition()
		val target = seekTarget
		val format = android.text.format.DateFormat.getTimeFormat(context)
		fun clock(epochS: Long) = format.format(Date(epochS * 1000))
		val state = ui.value
		val visible = state.loading || state.message != null || paused || target != null ||
			SystemClock.uptimeMillis() - lastKey < OVERLAY_MS
		ui.value = state.copy(
			title = title,
			visible = visible,
			paused = paused,
			startText = clock(start),
			endText = clock(end),
			positionText = clock(position) + "  ·  " + elapsedText(CatchUpModel.elapsed(position, start)),
			targetText = target?.let { "→ " + clock(it) },
			played = CatchUpModel.fraction(position, start, end),
			target = target?.let { CatchUpModel.fraction(it, start, end) },
			live = CatchUpModel.liveEdge(start, end, now)?.let { CatchUpModel.fraction(it, start, end) },
			liveLabel = context.getString(R.string.replay_live_edge),
			hint = context.getString(R.string.replay_hint),
		)
	}

	private fun elapsedText(seconds: Long): String {
		val h = seconds / 3600
		val m = (seconds % 3600) / 60
		val s = seconds % 60
		return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
	}
}

/** Everything the overlay draws. */
data class ReplayUi(
	val title: String = "",
	val visible: Boolean = true,
	val loading: Boolean = true,
	val paused: Boolean = false,
	val ended: Boolean = false,
	val message: String? = null,
	val startText: String = "",
	val endText: String = "",
	val positionText: String = "",
	val targetText: String? = null,
	val played: Float = 0f,
	val target: Float? = null,
	val live: Float? = null,
	val liveLabel: String = "",
	val hint: String = "",
)

@Composable
private fun ReplayOverlay(state: ReplayUi) {
	Box(modifier = Modifier.fillMaxSize()) {
		if (state.loading) {
			CircularProgressIndicator(color = GuideAccent, modifier = Modifier.align(Alignment.Center).size(48.dp))
		}
		if (!state.visible) return@Box
		Column(
			modifier = Modifier
				.align(Alignment.BottomCenter)
				.fillMaxWidth()
				.background(Brush.verticalGradient(listOf(ComposeColor.Transparent, ComposeColor(0xE6000000))))
				.padding(start = 48.dp, end = 48.dp, top = 48.dp, bottom = 32.dp),
		) {
			if (state.message != null) {
				Text(
					text = state.message,
					fontSize = 16.sp,
					color = ComposeColor.White,
					modifier = Modifier
						.background(ComposeColor(0xCC1D1A33), RoundedCornerShape(6.dp))
						.padding(horizontal = 14.dp, vertical = 8.dp),
				)
				Spacer(Modifier.height(16.dp))
			}
			Row(verticalAlignment = Alignment.Bottom) {
				Text(
					text = (if (state.paused) "❚❚  " else "") + state.title,
					fontSize = 24.sp,
					fontWeight = FontWeight.Medium,
					color = ComposeColor.White,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					modifier = Modifier.weight(1f),
				)
				Text(text = state.hint, fontSize = 13.sp, color = GuideTextMuted)
			}
			Spacer(Modifier.height(10.dp))
			Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
				Text(text = state.positionText, fontSize = 15.sp, color = ComposeColor.White)
				if (state.targetText != null) Text(text = state.targetText, fontSize = 15.sp, color = GuideAccent, fontWeight = FontWeight.Medium)
			}
			Spacer(Modifier.height(8.dp))
			ProgressBar(state)
			Spacer(Modifier.height(6.dp))
			Row(modifier = Modifier.fillMaxWidth()) {
				Text(text = state.startText, fontSize = 13.sp, color = GuideTextMuted, modifier = Modifier.weight(1f))
				if (state.live != null) {
					Text(text = "● " + state.liveLabel, fontSize = 13.sp, color = ComposeColor(0xFFE0533D))
					Spacer(Modifier.size(12.dp))
				}
				Text(text = state.endText, fontSize = 13.sp, color = GuideTextMuted)
			}
		}
	}
}

/** start..end: played in purple, what hasn't aired yet darker, the seek target as a white tick. */
@Composable
private fun ProgressBar(state: ReplayUi) {
	Canvas(modifier = Modifier.fillMaxWidth().height(10.dp)) {
		val h = size.height
		val barH = h * 0.6f
		val top = (h - barH) / 2
		val radius = CornerRadius(barH / 2, barH / 2)
		drawRoundRect(ComposeColor(0x66FFFFFF), Offset(0f, top), Size(size.width, barH), radius)
		state.live?.let { live ->
			// Not aired yet: can't be reached
			drawRect(ComposeColor(0x99000000), Offset(size.width * live, top), Size(size.width * (1 - live), barH))
			drawRect(ComposeColor(0xFFE0533D), Offset(size.width * live - 1.5f, 0f), Size(3f, h))
		}
		drawRoundRect(GuideAccent, Offset(0f, top), Size(size.width * state.played, barH), radius)
		state.target?.let { target ->
			drawRect(ComposeColor.White, Offset(size.width * target - 2f, 0f), Size(4f, h))
		}
	}
}
