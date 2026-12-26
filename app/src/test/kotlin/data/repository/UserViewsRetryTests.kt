package org.jellyfin.androidtv.data.repository

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.androidtv.auth.repository.Session
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.sdk.api.client.HttpClientOptions
import org.jellyfin.sdk.api.okhttp.OkHttpFactory
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.api.UserDto
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * The libraries are read once and kept until the user changes. A server that couldn't answer
 * that one request (just restarted, Wi-Fi not up yet) left the libraries menu empty until the
 * app was restarted.
 */
class UserViewsRetryTests : FunSpec({
	/** Answers the first [failures] requests for each path with [status], then normally. */
	class FakeJellyfin(private val status: Int, private val failures: Int) : AutoCloseable {
		val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
		val requests = CopyOnWriteArrayList<String>()

		init {
			thread(isDaemon = true) {
				while (true) {
					val client = try { socket.accept() } catch (_: SocketException) { break }
					client.use {
						val head = StringBuilder()
						while (!head.endsWith("\r\n\r\n")) {
							val b = client.getInputStream().read()
							if (b < 0) break
							head.append(b.toChar())
						}
						val path = head.lineSequence().first().split(" ").getOrElse(1) { "" }.substringBefore('?')
						requests += path
						val code = if (requests.count { it == path } <= failures) status else 200
						val type = if (path == "/UserViews") ""","CollectionType":"movies"""" else ""
						val body = """{"Items":[{"Id":"0000000000000000000000000000aa01","Name":"x","Type":"CollectionFolder","IsFolder":true,"ServerId":"s"$type}],"TotalRecordCount":1,"StartIndex":0}"""
						runCatching {
							client.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
						}
					}
				}
			}
		}

		override fun close() = socket.close()
	}

	fun repo(server: FakeJellyfin): UserViewsRepositoryImpl {
		val factory = OkHttpFactory()
		val api = factory.create("http://127.0.0.1:${server.socket.localPort}", "token", ClientInfo("test", "1"), DeviceInfo("test", "test"), HttpClientOptions(), factory)
		val sessions = mockk<SessionRepository>(relaxed = true)
		every { sessions.currentSession } returns MutableStateFlow(Session(userId = UUID.randomUUID(), serverId = UUID.randomUUID(), accessToken = "token"))
		val users = mockk<UserRepository>(relaxed = true)
		every { users.currentUser } returns MutableStateFlow<UserDto?>(null)
		return UserViewsRepositoryImpl(api, sessions, users)
	}

	test("the libraries appear once the server answers, after one failed request") {
		FakeJellyfin(status = 503, failures = 1).use { server ->
			val repo = repo(server)
			runBlocking {
				repo.views.first() // the menu opens at once, empty for now
				withTimeoutOrNull(8_000) { repo.views.first { it.isNotEmpty() } }?.size shouldBe 1
				withTimeoutOrNull(8_000) { repo.allViews.first { it.isNotEmpty() } }?.size shouldBe 1
				withTimeoutOrNull(8_000) { repo.recordingFolderIds.first { it.isNotEmpty() } }?.size shouldBe 1
			}
		}
	}

	test("a server that answers is asked once") {
		FakeJellyfin(status = 503, failures = 0).use { server ->
			val repo = repo(server)
			runBlocking {
				repo.views.first().size shouldBe 1
				delay(3_000)
			}
			server.requests.count { it == "/UserViews" } shouldBe 1
		}
	}

	test("a refusal is final: empty, and not asked again") {
		FakeJellyfin(status = 403, failures = 100).use { server ->
			val repo = repo(server)
			runBlocking {
				repo.views.first().size shouldBe 0
				delay(3_000)
			}
			server.requests.count { it == "/UserViews" } shouldBe 1
		}
	}
})
