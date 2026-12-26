package org.jellyfin.androidtv.data.repository

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jellyfin.androidtv.auth.repository.Session
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpClientOptions
import org.jellyfin.sdk.api.okhttp.OkHttpFactory
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.api.UserDto
import org.jellyfin.sdk.model.serializer.toUUID
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.system.measureTimeMillis

/**
 * The libraries menu (toolbar / sidebar) opened the "Recordings" library -- a library on the
 * DVR's recording folder, a plain folder library to Jellyfin -- as a folder browse: a different
 * page from the one Live TV's Recordings button opens. Jellyfin names those libraries in
 * GET /LiveTv/Recordings/Folders; the repository keeps their ids so the menu opens Live TV's
 * Recordings for them.
 */
class RecordingFoldersTests : FunSpec({
	class FakeJellyfin(private val status: Int, private val folders: String, private val answersAfterMs: Long = 0) : AutoCloseable {
		val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
		val baseUrl = "http://127.0.0.1:${socket.localPort}"
		val requests = CopyOnWriteArrayList<String>()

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
								if (b < 0) break
								head.append(b.toChar())
							}
							val target = head.lineSequence().first().split(" ")[1]
							requests += target
							val path = target.substringBefore('?')
							val (code, body) = when (path) {
								"/LiveTv/Recordings/Folders" -> {
									Thread.sleep(answersAfterMs)
									status to folders
								}
								else -> 200 to """{"Items":[],"TotalRecordCount":0,"StartIndex":0}"""
							}
							val bytes = body.toByteArray()
							try {
								client.getOutputStream().apply {
									write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
									write(bytes)
									flush()
								}
							} catch (_: SocketException) {
							}
						}
					}
				}
			}
		}

		override fun close() = socket.close()
	}

	val recordings = "0000000000000000000000000000aa01".toUUID()
	val movies = "0000000000000000000000000000aa02".toUUID()
	val folders = """{"Items":[{"Id":"0000000000000000000000000000aa01","Name":"Recordings","Type":"CollectionFolder","IsFolder":true,"ServerId":"s"}],"TotalRecordCount":1,"StartIndex":0}"""

	fun repo(server: FakeJellyfin, userId: UUID = UUID.randomUUID()): UserViewsRepositoryImpl {
		val factory = OkHttpFactory()
		val api: ApiClient = factory.create(server.baseUrl, "token", ClientInfo("test", "1"), DeviceInfo("test", "test"), HttpClientOptions(), factory)
		val session = Session(userId = userId, serverId = UUID.randomUUID(), accessToken = "token")
		val sessions = mockk<SessionRepository>(relaxed = true)
		every { sessions.currentSession } returns MutableStateFlow(session)
		val users = mockk<UserRepository>(relaxed = true)
		every { users.currentUser } returns MutableStateFlow<UserDto?>(null)
		return UserViewsRepositoryImpl(api, sessions, users)
	}

	test("the library on the recording folder is known as one, other libraries aren't") {
		FakeJellyfin(200, folders).use { server ->
			val repo = repo(server)
			runBlocking { withTimeout(10_000) { repo.recordingFolderIds.first { it.isNotEmpty() } } }

			repo.isRecordingFolder(recordings) shouldBe true
			repo.isRecordingFolder(movies) shouldBe false
			repo.isRecordingFolder(null) shouldBe false
		}
	}

	test("a Movies library Jellyfin also records films into keeps its own page") {
		// Jellyfin 10.11.8 with the movie recording path set to the library's folder
		val shared = """{"Items":[{"Id":"0000000000000000000000000000aa02","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies","IsFolder":true,"ServerId":"s"},{"Id":"0000000000000000000000000000aa01","Name":"Recordings","Type":"CollectionFolder","IsFolder":true,"ServerId":"s"}],"TotalRecordCount":2,"StartIndex":0}"""
		FakeJellyfin(200, shared).use { server ->
			val repo = repo(server)
			runBlocking { withTimeout(10_000) { repo.recordingFolderIds.first { it.isNotEmpty() } } }

			repo.isRecordingFolder(recordings) shouldBe true
			repo.isRecordingFolder(movies) shouldBe false
		}
	}

	test("a launcher card on a cold start waits for the server's answer, then opens Recordings") {
		FakeJellyfin(200, folders, answersAfterMs = 300).use { server ->
			val repo = repo(server)
			repo.isRecordingFolder(recordings) shouldBe false // the first question starts the request

			runBlocking { repo.awaitRecordingFolders() }
			repo.isRecordingFolder(recordings) shouldBe true
			repo.isRecordingFolder(movies) shouldBe false
		}
	}

	test("a server that refuses, or is slow, doesn't hold the launcher card up") {
		FakeJellyfin(403, "").use { server ->
			val repo = repo(server)
			measureTimeMillis { runBlocking { repo.awaitRecordingFolders(timeoutMs = 10_000) } } shouldBeLessThan 5_000
			repo.isRecordingFolder(recordings) shouldBe false
		}
		FakeJellyfin(200, folders, answersAfterMs = 5_000).use { server ->
			val repo = repo(server)
			measureTimeMillis { runBlocking { repo.awaitRecordingFolders(timeoutMs = 200) } } shouldBeLessThan 3_000
			repo.isRecordingFolder(recordings) shouldBe false
		}
	}

	test("it asks for the signed-in user's recording folders") {
		val user = "0000000000000000000000000000bb01".toUUID()
		FakeJellyfin(200, folders).use { server ->
			val repo = repo(server, user)
			runBlocking { withTimeout(10_000) { repo.recordingFolderIds.first { it.isNotEmpty() } } }

			server.requests.any { it.startsWith("/LiveTv/Recordings/Folders") && it.replace("-", "").contains("0000000000000000000000000000bb01", ignoreCase = true) } shouldBe true
		}
	}

	test("a server without Live TV (or one that fails) leaves every library opening as before") {
		FakeJellyfin(500, """{"error":"x"}""").use { server ->
			val repo = repo(server)
			runBlocking { withTimeout(10_000) { while (server.requests.none { it.startsWith("/LiveTv/Recordings/Folders") }) Thread.sleep(20) } }
			Thread.sleep(200)

			repo.isRecordingFolder(recordings) shouldBe false
		}
	}
})
