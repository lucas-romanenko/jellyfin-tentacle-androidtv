package org.jellyfin.androidtv.ui.playback

import android.content.Context
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.androidtv.data.syncplay.SyncPlayManager
import org.jellyfin.androidtv.data.syncplay.SyncPlayState
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.ui.navigation.Destination
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaType
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.util.UUID

/** "Play now" from a phone while a title is open on the TV: the new one opened, and both closed. */
class PlayOverPlayerTests : FunSpec({
	fun title(mediaType: MediaType) = BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.EPISODE, mediaType = mediaType)

	class Tv(player: CustomPlaybackOverlayFragment?) {
		val opened = mutableListOf<Pair<String, Boolean>>()
		private val navigation = mockk<NavigationRepository>(relaxed = true) {
			every { navigate(any<Destination>()) } answers {
				opened += (firstArg<Destination>() as Destination.Fragment).fragment.simpleName!! to false
			}
			every { navigate(any(), any()) } answers {
				opened += (firstArg<Destination>() as Destination.Fragment).fragment.simpleName!! to secondArg<Boolean>()
			}
		}
		private val syncPlay = mockk<SyncPlayManager> { every { state } returns MutableStateFlow(SyncPlayState()) }
		private val container = PlaybackControllerContainer().apply {
			if (player != null) playbackController = mockk(relaxed = true) { every { fragment } returns player }
		}
		private val launcher = PlaybackLauncher(
			mockk(relaxed = true), mockk(relaxed = true), navigation,
			mockk<UserPreferences>(relaxed = true) { every { this@mockk[UserPreferences.useExternalPlayer] } returns false },
			syncPlay, container,
		)

		fun play(item: BaseItemDto, replace: Boolean = false) =
			launcher.launch(mockk<Context>(relaxed = true), listOf(item), 0, replace)
	}

	fun player(makesWay: (open: (Boolean) -> Unit) -> Unit) = mockk<CustomPlaybackOverlayFragment> {
		every { makeWay(any()) } answers { makesWay(firstArg()) }
	}

	beforeTest {
		startKoin { modules(module { single { mockk<ThemeMusicPlayer>(relaxed = true) } }) }
		// Without its arguments: a Bundle isn't there in a unit test
		mockkObject(Destinations)
		every { Destinations.videoPlayer(any()) } returns Destination.Fragment(CustomPlaybackOverlayFragment::class)
	}
	afterTest {
		stopKoin()
		unmockkObject(Destinations)
	}

	val video = CustomPlaybackOverlayFragment::class.simpleName!!

	test("the open player ends first, then the new one takes its place") {
		var ended: ((Boolean) -> Unit)? = null
		val old = player { ended = it }
		val tv = Tv(old)

		tv.play(title(MediaType.VIDEO), replace = true)
		verify(exactly = 1) { old.makeWay(any()) }
		tv.opened.shouldBeEmpty()

		ended!!(true)
		tv.opened shouldContainExactly listOf(video to true)
	}

	test("music over a video: the video's page gives way too") {
		val tv = Tv(player { it(true) })
		tv.play(title(MediaType.AUDIO))
		tv.opened.map { it.second } shouldContainExactly listOf(true)
	}

	test("a player already closing isn't replaced: the page under it stays") {
		val tv = Tv(player { it(false) })
		tv.play(title(MediaType.VIDEO), replace = true)
		tv.opened shouldContainExactly listOf(video to false)
	}

	test("no player open: as asked") {
		val tv = Tv(null)
		tv.play(title(MediaType.VIDEO))
		tv.play(title(MediaType.VIDEO), replace = true)
		tv.opened shouldContainExactly listOf(video to false, video to true)
	}
})
