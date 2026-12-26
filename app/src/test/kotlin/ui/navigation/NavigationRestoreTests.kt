package org.jellyfin.androidtv.ui.navigation

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.androidtv.ui.home.HomeFragment
import org.jellyfin.androidtv.ui.search.SearchFragment

/**
 * Android ends the app's process in the background and later opens MainActivity again with the
 * screens it had (DestinationFragmentView keeps them). The repository's history was lost with
 * the process, so Back on such a screen closed the app instead of going back.
 */
class NavigationRestoreTests : FunSpec({
	fun args() = mockk<android.os.Bundle>(relaxed = true) { every { this@mockk.toString() } returns "Bundle[]" }
	val home = Destination.Fragment(HomeFragment::class, args())
	fun search() = Destination.Fragment(SearchFragment::class, args())

	test("Back goes through the restored screens, and Home goes back to the first one") {
		val repository = NavigationRepositoryImpl(home)
		repository.restore(listOf(home, search(), search()))
		repository.goBack() shouldBe true
		repository.canGoBack shouldBe true
		repository.goHome()
		repository.pendingAction shouldBe NavigationAction.PopToFirst
		repository.canGoBack shouldBe false
	}

	test("a screen that was asked for meanwhile wins") {
		val repository = NavigationRepositoryImpl(home)
		repository.reset(null, clearHistory = true)
		repository.restore(listOf(home, search()))
		repository.canGoBack shouldBe false
	}

	test("the process still lives: its history stays") {
		val repository = NavigationRepositoryImpl(home)
		repository.navigate(search())
		repository.onActionHandled(repository.pendingAction!!)
		repository.restore(listOf(home, search(), search()))
		repository.goBack()
		repository.canGoBack shouldBe false
	}
})
