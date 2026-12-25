package org.jellyfin.androidtv.ui.playback

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A subtitle Jellyfin is still extracting sends nothing for minutes; the player must wait for it (#261). */
class SubtitleReadTimeoutTests : FunSpec({
	// Answers every request after [delayMs], like Jellyfin extracting a subtitle first.
	fun slowServer(delayMs: Long): ServerSocket {
		val sock = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
		thread(isDaemon = true) {
			while (!sock.isClosed) {
				val c = try { sock.accept() } catch (e: Exception) { break }
				thread(isDaemon = true) {
					c.use {
						val r = it.getInputStream().bufferedReader()
						while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
						Thread.sleep(delayMs)
						val body = "WEBVTT\n".toByteArray()
						it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/vtt\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
						it.getOutputStream().flush()
					}
				}
			}
		}
		return sock
	}

	// The player's client: a short read timeout, subtitles given a longer one (scaled down: 300 ms vs 5 s).
	val client = OkHttpClient.Builder().readTimeout(300, TimeUnit.MILLISECONDS).build()
		.withSubtitleReadTimeout(5, TimeUnit.SECONDS)

	test("a subtitle that takes longer than the read timeout to prepare still arrives") {
		val s = slowServer(1_000)
		val url = "http://127.0.0.1:${s.localPort}/Videos/abc/def/Subtitles/3/0/Stream.vtt"
		client.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() shouldBe "WEBVTT\n" }
		s.close()
	}

	test("a stalled video request still times out") {
		val s = slowServer(1_000)
		val url = "http://127.0.0.1:${s.localPort}/Videos/abc/stream.mkv"
		shouldThrow<InterruptedIOException> { client.newCall(Request.Builder().url(url).build()).execute().close() }
		s.close()
	}

	test("subtitle paths are recognised, video paths are not") {
		isSubtitleRequest("/Videos/abc/def/Subtitles/3/0/Stream.vtt") shouldBe true
		isSubtitleRequest("/videos/abc/def/subtitles/3/subtitles.m3u8") shouldBe true
		isSubtitleRequest("/Videos/abc/main.m3u8") shouldBe false
		isSubtitleRequest("/Videos/abc/stream.mkv") shouldBe false
	}
})
