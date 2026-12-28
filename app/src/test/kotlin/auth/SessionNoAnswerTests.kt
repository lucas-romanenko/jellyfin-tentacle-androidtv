package org.jellyfin.androidtv.auth.repository

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.jellyfin.androidtv.auth.model.AuthenticationStoreServer
import org.jellyfin.androidtv.auth.model.AuthenticationStoreUser
import org.jellyfin.androidtv.auth.model.AuthenticatingState
import org.jellyfin.androidtv.auth.model.AutomaticAuthenticateMethod
import org.jellyfin.androidtv.auth.model.PrivateUser
import org.jellyfin.androidtv.auth.model.Server
import org.jellyfin.androidtv.auth.model.ServerUnavailableState
import org.jellyfin.androidtv.auth.store.AuthenticationPreferences
import org.jellyfin.androidtv.auth.store.AuthenticationStore
import org.jellyfin.androidtv.ui.home.HomeTiming
import org.jellyfin.sdk.api.client.HttpClientOptions
import org.jellyfin.sdk.api.okhttp.OkHttpFactory
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.api.UserDto
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A server that doesn't answer isn't a sign-out: the sign-in is kept and used again once it does. */
class SessionNoAnswerTests : FunSpec({
	val session = Session(userId = UUID.randomUUID(), serverId = UUID.randomUUID(), accessToken = "token")

	// Its clock is Android's
	beforeSpec { mockkObject(HomeTiming); every { HomeTiming.mark(any()) } returns Unit }
	afterSpec { unmockkObject(HomeTiming) }

	/** A server that answers with [status]; null hangs up without an answer. */
	class Fake(@Volatile var status: Int?) : AutoCloseable {
		val asked = AtomicInteger()
		private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
		val url = "http://127.0.0.1:${socket.localPort}"
		private val user = Json.encodeToString(
			UserDto.serializer(),
			UserDto(id = session.userId, name = "Ann", hasPassword = true, hasConfiguredPassword = true, hasConfiguredEasyPassword = false),
		)

		init {
			thread(isDaemon = true) {
				runCatching {
					while (true) socket.accept().use { client ->
						val input = client.getInputStream().bufferedReader()
						while (!input.readLine().isNullOrEmpty()) Unit
						asked.incrementAndGet()
						val code = status ?: return@use
						val body = if (code == 200) user else ""
						client.getOutputStream().write(
							"HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray()
						)
					}
				}
			}
		}

		override fun close() = socket.close()
	}

	fun store(url: String) = mockk<AuthenticationStore>().also { store ->
		every { store.getServer(session.serverId) } returns AuthenticationStoreServer(name = "Home", address = url)
		every { store.getUser(session.serverId, session.userId) } returns AuthenticationStoreUser(name = "Ann", accessToken = session.accessToken)
	}

	fun repository(url: String): SessionRepository {
		val store = store(url)
		val servers = mockk<ServerRepository>(relaxed = true)
		coEvery { servers.getServer(session.serverId, any()) } returns Server(session.serverId, "Home", url, version = "10.11.8")
		val device = DeviceInfo("test", "test")
		val factory = OkHttpFactory()
		return SessionRepositoryImpl(
			mockk(relaxed = true), store, factory.create(url, null, ClientInfo("test", "1"), device, HttpClientOptions(), factory),
			mockk(relaxed = true), device, UserRepositoryImpl(), servers,
			mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
		)
	}

	suspend fun SessionRepository.signIn() = switchCurrentSession(session.serverId, session.userId)

	for ((name, status) in listOf("no answer" to null, "a server still starting (503)" to 503)) test("$name: nobody is signed in, and it isn't a refusal") {
		Fake(status).use { server ->
			val repository = repository(server.url)
			repository.signIn() shouldBe false
			repository.currentSession.value shouldBe null
			repository.unanswered.value shouldBe session
			repository.state.value shouldBe SessionRepositoryState.READY
		}
	}

	test("a refused sign-in (401) isn't tried again") {
		Fake(401).use { server ->
			val repository = repository(server.url)
			repository.signIn() shouldBe false
			repository.unanswered.value shouldBe null
		}
	}

	test("signed in by itself once the server answers") {
		Fake(null).use { server ->
			val repository = repository(server.url)
			repository.signIn()
			val retries = launch { repository.retryUnanswered(waitMs = 20) { true } }
			while (server.asked.get() < 4) delay(5)
			repository.currentSession.value shouldBe null
			server.status = 200
			withTimeout(10_000) { repository.currentSession.filterNotNull().first() } shouldBe session
			repository.unanswered.value shouldBe null
			retries.cancel()
		}
	}

	test("nothing is tried while someone is typing") {
		Fake(null).use { server ->
			val repository = repository(server.url)
			repository.signIn()
			val before = server.asked.get()
			val retries = launch { repository.retryUnanswered(waitMs = 10) { false } }
			delay(200)
			server.asked.get() shouldBe before
			retries.cancel()
		}
	}

	test("pressing the name says the server is away, it doesn't ask for the password") {
		Fake(null).use { server ->
			val preferences = mockk<AuthenticationPreferences>()
			every { preferences[AuthenticationPreferences.alwaysAuthenticate] } returns false
			val authentication = AuthenticationRepositoryImpl(
				mockk(relaxed = true), repository(server.url), store(server.url), mockk(relaxed = true), preferences, DeviceInfo("test", "test"), mockk(relaxed = true),
			)
			val user = PrivateUser(session.userId, session.serverId, "Ann", session.accessToken, null, 0)
			authentication.authenticate(Server(session.serverId, "Home", server.url, version = "10.11.8"), AutomaticAuthenticateMethod(user)).toList() shouldBe
				listOf(AuthenticatingState, ServerUnavailableState)
		}
	}

	test("switching user on purpose ends the retries") {
		Fake(null).use { server ->
			val repository = repository(server.url)
			repository.signIn()
			repository.destroyCurrentSession()
			repository.unanswered.value shouldBe null
		}
	}
	test("a retry does nothing once someone signed in meanwhile") {
		Fake(null).use { server ->
			val repository = repository(server.url)
			repository.signIn()
			server.status = 200
			repository.signIn() shouldBe true
			val before = server.asked.get()
			repository.signInAgain(session) shouldBe false
			server.asked.get() shouldBe before
		}
	}

	test("the retry asks with the unanswered sign-in, so another server's list can refuse it") {
		Fake(null).use { server ->
			val repository = repository(server.url)
			repository.signIn()
			val before = server.asked.get()
			val asked = mutableListOf<Session>()
			val retries = launch { repository.retryUnanswered(waitMs = 10) { asked += it; false } }
			delay(100)
			retries.cancel()
			asked.first() shouldBe session
			server.asked.get() shouldBe before
		}
	}
})
