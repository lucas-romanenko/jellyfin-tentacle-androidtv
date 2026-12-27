package org.jellyfin.androidtv.data.eventhandling

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.TimeoutException
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.coroutines.cancellation.CancellationException

/** "Display content" from another device: the item is read off the main thread, and a failed read closes nothing. */
class ReadRemoteItemTests : FunSpec({
	val id = UUID.randomUUID()

	test("the item is not read on the thread that asks") {
		Executors.newSingleThreadExecutor { Thread(it, "main-like") }.asCoroutineDispatcher().use { main ->
			withContext(main) {
				Thread.currentThread().name.substringBefore(" @") shouldBe "main-like"
				val readOn = readRemoteItem(id) { Thread.currentThread().name.substringBefore(" @") }
				readOn shouldNotBe "main-like"
				Thread.currentThread().name.substringBefore(" @") shouldBe "main-like"
			}
		}
	}

	test("an item that is gone, or a server that doesn't answer: nothing to show, no crash") {
		readRemoteItem<String>(id) { throw InvalidStatusException(404) } shouldBe null
		readRemoteItem<String>(id) { throw TimeoutException("away") } shouldBe null
	}

	test("a cancelled read stays cancelled") {
		shouldThrow<CancellationException> { readRemoteItem<String>(id) { throw CancellationException("left") } }
	}
})
