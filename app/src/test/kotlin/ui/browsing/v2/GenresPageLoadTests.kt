package org.jellyfin.androidtv.ui.browsing.v2

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.sdk.api.client.HttpClientOptions
import org.jellyfin.sdk.api.okhttp.OkHttpFactory
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import timber.log.Timber
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The Genres page took half a minute and more on a big library: the genre list also held the TV
 * guide's genres, and every genre was asked for twice (a picture, then a count). Leaving the page
 * before it was done was logged as the error "Failed to load genres".
 */
class GenresPageLoadTests : FunSpec({
	class FakeJellyfin : AutoCloseable {
		val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
		val requests = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
		val asked = CountDownLatch(1)

		/** Set: /Genres answers only once this is counted down. */
		@Volatile var hold: CountDownLatch? = null

		private fun genre(n: Int, name: String) = """{"Id":"0000000000000000000000000000000$n","Name":"$name","Type":"Genre","ServerId":"s"}"""
		private fun item(tags: String) = """{"Id":"000000000000000000000000000000aa","Name":"x","Type":"Movie","BackdropImageTags":[$tags]}"""
		private fun page(items: String, total: Int) = """{"Items":[$items],"TotalRecordCount":$total,"StartIndex":0}"""

		private fun answer(target: String): String {
			val path = target.substringBefore('?')
			val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.groupBy(
				{ URLDecoder.decode(it.substringBefore('='), "UTF-8").lowercase() },
				{ URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") },
			).mapValues { (_, v) -> v.joinToString(",") }
			requests += path to query
			return when (path) {
				"/Genres" -> {
					asked.countDown()
					hold?.await(30, TimeUnit.SECONDS)
					val library = listOf(genre(1, "Action"), genre(2, "Drama"), genre(3, "Empty"))
					// As Jellyfin: the guide's genres are in the list unless it is asked for types
					val guide = listOf(genre(4, "Guide Talk"), genre(5, "Guide News"))
					page((if ("includeitemtypes" in query) library else library + guide).joinToString(","), 0)
				}
				"/Items" -> {
					val backdropOnly = "imagetypes" in query
					when (query["genres"]) {
						"Action" -> page(if (query["limit"] == "0") "" else item(""""tagA""""), if (backdropOnly) 8 else 10)
						// Its random title has no backdrop
						"Drama" -> page(if (query["limit"] == "0") "" else item(if (backdropOnly) """"tagD"""" else ""), if (backdropOnly) 3 else 4)
						else -> page("", 0)
					}
				}
				else -> page("", 0)
			}
		}

		init {
			thread(isDaemon = true) {
				while (true) {
					val client = try { socket.accept() } catch (_: SocketException) { break }
					thread(isDaemon = true) {
						client.use {
							val input = client.getInputStream()
							val head = StringBuilder()
							while (!head.endsWith("\r\n\r\n")) {
								val b = input.read()
								if (b < 0) return@use
								head.append(b.toChar())
							}
							val body = answer(head.lineSequence().first().split(" ")[1]).toByteArray()
							try {
								client.getOutputStream().apply {
									write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
									write(body)
									flush()
								}
							} catch (_: Exception) {
								// the page was left
							}
						}
					}
				}
			}
		}

		override fun close() = socket.close()
	}

	lateinit var server: FakeJellyfin
	lateinit var job: Job
	val problems = CopyOnWriteArrayList<String>()
	val tree = object : Timber.Tree() {
		override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
			if (priority >= android.util.Log.WARN) problems += message.lineSequence().first()
		}
	}

	beforeTest {
		server = FakeJellyfin()
		problems.clear()
		Timber.plant(tree)
		job = SupervisorJob()
		mockkStatic("androidx.lifecycle.ViewModelKt")
		every { any<ViewModel>().viewModelScope } returns CoroutineScope(job + Dispatchers.Default)
	}
	afterTest {
		server.hold?.countDown()
		Timber.uproot(tree)
		unmockkAll()
		server.close()
	}

	fun model(): GenresGridViewModel {
		val factory = OkHttpFactory()
		val api = factory.create(
			"http://127.0.0.1:${server.socket.localPort}", null,
			ClientInfo("test", "1"), DeviceInfo("test", "test"), HttpClientOptions(), factory,
		)
		val preferences = mockk<UserPreferences>()
		every { preferences[UserPreferences.enableMultiServerLibraries] } returns false
		return GenresGridViewModel(api, mockk(), mockk(), preferences)
	}

	test("one request a genre, none for the guide's genres, and the same tiles") {
		val state = runBlocking {
			val model = model()
			model.initialize(null, null)
			withTimeout(20_000) { model.uiState.first { !it.isLoading } }
		}

		// The count is every title, also those without a backdrop; a genre without titles has no tile
		state.genres.map { it.name to it.itemCount } shouldBe listOf("Action" to 10, "Drama" to 4)
		state.genres[0].backdropUrl!! shouldContain "tagA"
		state.genres[1].backdropUrl!! shouldContain "tagD"

		val items = server.requests.filter { it.first == "/Items" }.map { it.second }
		items.groupingBy { it["genres"] }.eachCount() shouldBe mapOf("Action" to 1, "Drama" to 2, "Empty" to 1)
		items.forEach {
			it["enableuserdata"] shouldBe "false"
			("fields" in it) shouldBe false
		}
		problems.shouldBeEmpty()
	}

	test("leaving the page while it loads is no error") {
		server.hold = CountDownLatch(1)
		runBlocking {
			model().initialize(null, null)
			server.asked.await(20, TimeUnit.SECONDS) shouldBe true
			withTimeout(20_000) { job.cancelAndJoin() }
		}
		problems.shouldBeEmpty()
	}

	test("a server that fails is still an error") {
		server.close()
		runBlocking {
			val model = model()
			model.initialize(null, null)
			withTimeout(20_000) { model.uiState.first { !it.isLoading } }
		}
		problems shouldContain "Failed to load genres"
	}
})
