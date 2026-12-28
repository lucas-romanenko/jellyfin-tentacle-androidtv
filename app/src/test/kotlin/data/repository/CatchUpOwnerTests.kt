package org.jellyfin.androidtv.data.repository

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jellyfin.androidtv.auth.repository.UserRepositoryImpl
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.UserDto
import java.util.UUID

/** The replayable channels belong to whoever asked: another profile starts with none known. */
class CatchUpOwnerTests : FunSpec({
	val channel = UUID.randomUUID()
	fun user() = UserDto(id = UUID.randomUUID(), name = "x", hasPassword = false, hasConfiguredPassword = false, hasConfiguredEasyPassword = false)

	fun repository(users: UserRepositoryImpl): CatchUpRepository {
		val api = mockk<ApiClient>()
		every { api.baseUrl } returns "http://tentacle.test"
		every { api.accessToken } returns "token"
		val body = """{"channels":[{"item_id":"${catchUpKey(channel.toString())}","days":3}]}"""
		val client = OkHttpClient.Builder().addInterceptor { chain ->
			Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
				.body(body.toResponseBody("application/json".toMediaType())).build()
		}.build()
		return CatchUpRepository(api, users, client)
	}

	test("the person who asked sees their channels") {
		val users = UserRepositoryImpl().apply { setCurrentUser(user()) }
		val repository = repository(users)
		repository.refreshChannels() shouldBe true
		repository.known shouldBe true
		repository.daysFor(channel) shouldBe 3
	}

	test("after a switch to another profile nothing is known until it asks") {
		val users = UserRepositoryImpl().apply { setCurrentUser(user()) }
		val repository = repository(users)
		repository.refreshChannels()
		users.setCurrentUser(user())
		repository.known shouldBe false
		repository.daysFor(channel) shouldBe null
		repository.refreshChannels()
		repository.daysFor(channel) shouldBe 3
	}
})
