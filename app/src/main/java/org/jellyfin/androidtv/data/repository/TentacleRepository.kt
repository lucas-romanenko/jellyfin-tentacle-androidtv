package org.jellyfin.androidtv.data.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import timber.log.Timber

/**
 * Repository for communicating with the Tentacle Jellyfin plugin endpoints.
 *
 * The Tentacle plugin exposes custom API endpoints on the Jellyfin server:
 * - GET /TentacleHome/Sections?userId={userId} — list of home screen sections
 * - GET /TentacleHome/Section/{playlistId}?userId={userId} — items for a section
 * - GET /TentacleHome/Hero?userId={userId} — hero/spotlight items
 *
 * These endpoints return standard Jellyfin BaseItemDto objects, so the existing
 * CardPresenter and item navigation work without modification.
 */
class TentacleRepository(
	private val context: android.content.Context,
	private val api: ApiClient,
	private val userRepository: UserRepository,
	private val httpClient: OkHttpClient,
) {
	private val json = Json {
		ignoreUnknownKeys = true
		isLenient = true
		coerceInputValues = true
	}

	// Short-timeout client for the availability probe only. If the plugin is slow
	// or down, the home screen must fall back fast instead of hanging on the
	// default (much longer) OkHttp timeouts.
	private val probeClient: OkHttpClient by lazy {
		httpClient.newBuilder()
			.connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
			.readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
			.callTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
			.build()
	}

	// Adds and episode management wait for Radarr/Sonarr, which do a metadata refresh,
	// artwork download and disk scan before answering — 40-130 s is normal on a busy
	// instance, and the server keeps polling a slow add for up to 150 s. The plugin's own
	// add client waits 4 minutes (DiscoverController.AddClient). The shared client's 30 s
	// call timeout made the app report "Error: timeout" for adds that then succeeded.
	private val addClient: OkHttpClient by lazy {
		httpClient.newBuilder()
			.callTimeout(5, java.util.concurrent.TimeUnit.MINUTES)
			.readTimeout(5, java.util.concurrent.TimeUnit.MINUTES)
			.writeTimeout(1, java.util.concurrent.TimeUnit.MINUTES)
			.build()
	}

	/** The server's `detail` for a refused request, else just the status. */
	private fun errorReason(code: Int, body: String?): String {
		val detail = runCatching {
			json.parseToJsonElement(body.orEmpty()).let { it as? kotlinx.serialization.json.JsonObject }
				?.get("detail")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
		}.getOrNull()
		return detail?.takeIf { it.isNotBlank() } ?: "HTTP $code"
	}

	/** Hard ceiling on items per home row (matches backend/plugin cap). */
	private val maxRowItems = 30

	// ── On-device home cache ────────────────────────────────────────────────
	// Raw JSON bodies of the last successful home fetches, persisted per user.
	// Lets the home screen render instantly at launch (hero + rows) from disk,
	// then revalidate against the plugin in the background.

	private fun homeCacheDir(): java.io.File? {
		val userId = userRepository.currentUser.value?.id ?: return null
		return java.io.File(context.cacheDir, "tentacle-home/${userId.toString().replace("-", "")}")
	}

	private fun readHomeCache(name: String): String? = try {
		homeCacheDir()?.resolve(name)?.takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }
	} catch (e: Exception) {
		Timber.w(e, "Failed to read home cache $name")
		null
	}

	private fun writeHomeCache(name: String, body: String) {
		try {
			val dir = homeCacheDir() ?: return
			dir.mkdirs()
			dir.resolve(name).writeText(body)
		} catch (e: Exception) {
			Timber.w(e, "Failed to write home cache $name")
		}
	}

	private fun deleteHomeCache(name: String) {
		try {
			homeCacheDir()?.resolve(name)?.delete()
		} catch (_: Exception) { }
	}

	/** Last-known home sections from disk (null if never cached or home disabled). */
	suspend fun getCachedSections(): TentacleSectionsResponse? = withContext(Dispatchers.IO) {
		try {
			val body = readHomeCache("sections.json") ?: return@withContext null
			val result = json.decodeFromString<TentacleSectionsResponse>(body)
			if (result.enabled) result.withTentacleListRows() else null
		} catch (e: Exception) {
			Timber.w(e, "Failed to parse cached sections")
			null
		}
	}

	/** Last-known items for a section from disk (empty if never cached). */
	suspend fun getCachedSectionItems(playlistId: String): List<BaseItemDto> = withContext(Dispatchers.IO) {
		try {
			val body = readHomeCache("section-$playlistId.json") ?: return@withContext emptyList()
			json.decodeFromString<BaseItemDtoQueryResult>(body).items.take(maxRowItems)
		} catch (e: Exception) {
			Timber.w(e, "Failed to parse cached section $playlistId")
			emptyList()
		}
	}

	/** Last-known hero config from disk. */
	suspend fun getCachedHeroConfig(): TentacleHeroConfig? = withContext(Dispatchers.IO) {
		try {
			val body = readHomeCache("heroconfig.json") ?: return@withContext null
			json.decodeFromString<TentacleHeroConfig>(body)
		} catch (e: Exception) {
			null
		}
	}

	/** Last-known hero items from disk (empty if never cached). */
	suspend fun getCachedHeroItems(): List<BaseItemDto> = withContext(Dispatchers.IO) {
		try {
			val body = readHomeCache("hero.json") ?: return@withContext emptyList()
			json.decodeFromString<BaseItemDtoQueryResult>(body).items
		} catch (e: Exception) {
			emptyList()
		}
	}

	/**
	 * Check if the Tentacle plugin is available on the server.
	 * Caches the result for the session to avoid repeated failed requests.
	 */
	private var availabilityChecked = false
	private var isAvailable = false

	// Why Discover came back empty, when it was not "nothing matched": Tentacle
	// busy, not set up, or refusing this account. The plugin answers such a
	// request with an empty list plus {error, message}; null once a request
	// succeeds again. Shown in place of "no results" / a blank Discover page.
	private val _discoverUnavailable = MutableStateFlow<String?>(null)
	val discoverUnavailable: StateFlow<String?> = _discoverUnavailable.asStateFlow()

	private fun noteDiscover(error: String?, message: String?) {
		_discoverUnavailable.value = discoverProblem(error, message)
	}

	private fun noteDiscoverHttp(code: Int) =
		noteDiscover("http_$code", discoverHttpProblem(code))

	private fun noteDiscoverUnreachable() =
		noteDiscover("unreachable", DISCOVER_UNREACHABLE)

	// Activity download count for navbar badge
	private val _activityDownloadCount = MutableStateFlow(0)
	val activityDownloadCount: StateFlow<Int> = _activityDownloadCount.asStateFlow()

	// Server-side "card previews" policy ("all" | "local_only" | "off"), carried on
	// GET /TentacleHome/Toolbar (androidtv#47: a provider .strm card's ExoPlayer preview
	// opened four provider connections in fourteen seconds while scrolling one row, each
	// lingering 12-16s after focus moved past the card — on a connection-limited IPTV
	// account that cut a running recording). CardPresenter reads this synchronously via
	// .value on every card composition, so it must be updated as a side effect of
	// getToolbarConfig() rather than only returned from it. Until the first successful fetch,
	// and for older servers that omit the field, it is "local_only": a card never opens a
	// provider connection unless the server says previews may.
	private val _cardPreviewPolicy = MutableStateFlow("local_only")
	val cardPreviewPolicy: StateFlow<String> = _cardPreviewPolicy.asStateFlow()

	// Notification flow — emits new notifications for toast display
	private val _pendingNotifications = MutableStateFlow<List<TentacleNotification>>(emptyList())
	val pendingNotifications: StateFlow<List<TentacleNotification>> = _pendingNotifications.asStateFlow()
	private val knownNotificationIds = mutableSetOf<Int>()

	// The toasts, their dedupe set, the Activity badge and the cached plugin check belong to the
	// signed-in user (#81). HomeRowsFragment's reset runs only while its rows are on screen, so a
	// profile switch (a new Home) kept the previous profile's queued toasts. Unconfined: the reset
	// runs inside setCurrentUser, before the next profile's Home collects pendingNotifications.
	private var stateUserId: java.util.UUID? = userRepository.currentUser.value?.id

	init {
		userRepository.currentUser
			.filterNotNull()
			.onEach { user ->
				if (user.id != stateUserId) {
					stateUserId = user.id
					resetAvailabilityCache()
				}
			}
			.launchIn(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
	}

	fun bumpActivityDownloadCount(count: Int) {
		// Atomic read-modify-write — multiple callers (episode picker, pollers) may bump concurrently.
		_activityDownloadCount.update { it + count }
	}

	suspend fun checkAvailable(): Boolean {
		if (availabilityChecked) return isAvailable

		return withContext(Dispatchers.IO) {
			try {
				val url = buildUrl("/TentacleHome/Sections")
				val request = Request.Builder().url(url).get().build()
				probeClient.newCall(request).execute().use { response ->
					when {
						response.isSuccessful -> {
							// Definitive: plugin present and responding.
							isAvailable = true
							availabilityChecked = true
							Timber.i("Tentacle plugin detected on server")
						}
						response.code == 404 -> {
							// Definitive: plugin/endpoint absent. Cache so we stop probing.
							isAvailable = false
							availabilityChecked = true
							Timber.i("Tentacle plugin not available (HTTP 404)")
						}
						else -> {
							// Transient (5xx, 401, etc.) — don't cache, retry on next build.
							isAvailable = false
							Timber.i("Tentacle plugin probe inconclusive (HTTP ${response.code}), will retry")
						}
					}
					isAvailable
				}
			} catch (e: Exception) {
				// Transient (timeout, slow wifi, connection refused) — don't cache, retry later.
				Timber.w(e, "Tentacle plugin not reachable, will retry")
				isAvailable = false
				false
			}
		}
	}

	/**
	 * Fetch the list of home screen sections from the Tentacle plugin.
	 * Returns null if the plugin is not available, returns an error, or the home is off.
	 */
	suspend fun getSections(): TentacleSectionsResponse? = (fetchSections() as? SectionsAnswer.On)?.response

	/** The home sections, telling "home is off" apart from "no answer" (see [SectionsAnswer]). */
	suspend fun fetchSections(): SectionsAnswer = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleHome/Sections")
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).execute().use { response ->
				// The same endpoint as the availability probe: its answer settles that too, so Home's
				// first load asks once instead of probing first (H4).
				if (response.code == 404) {
					isAvailable = false
					availabilityChecked = true
				}
				if (!response.isSuccessful) return@withContext SectionsAnswer.Failed
				val body = response.body?.string() ?: return@withContext SectionsAnswer.Failed
				isAvailable = true
				availabilityChecked = true

				val result = json.decodeFromString<TentacleSectionsResponse>(body)
				if (!result.enabled) {
					// Home disabled server-side — drop the cache so the next launch
					// goes straight to the fallback sections instead of stale rows.
					deleteHomeCache("sections.json")
					return@withContext SectionsAnswer.Off(result.homeVersion)
				}

				writeHomeCache("sections.json", body)
				SectionsAnswer.On(result.withTentacleListRows())
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch Tentacle sections")
			SectionsAnswer.Failed
		}
	}

	// Home rows are fetched at most 4 at a time. Every row was asked for at once, and on a
	// busy server 25 parallel reads took 13-22 s each (some past the 30 s timeout) where one
	// at a time they take 0.4-5 s; a row that timed out was then dropped (androidtv #49).
	private val sectionFetchPermits = kotlinx.coroutines.sync.Semaphore(4)

	/**
	 * Items for one home row, and where they came from:
	 * - [SectionSource.SERVER]: the server's answer, possibly empty;
	 * - [SectionSource.SAVED_COPY]: the server did not answer (timeout, refused, 5xx), so the
	 *   row's last good answer from disk — a slow server no longer drops rows (#49);
	 * - [SectionSource.GONE]: the plugin's "not yours / not there" answer (400, 403, 404) — the
	 *   user can no longer see this playlist, so its saved copy is deleted and never shown again.
	 *   Other 4xx (408, 429 from a proxy or a busy server, 401) are "no answer" and keep it.
	 */
	suspend fun fetchSectionItems(playlistId: String): SectionFetch = withContext(Dispatchers.IO) {
		sectionFetchPermits.withPermit {
			try {
				val url = buildUrl(sectionItemsPath(playlistId))
				val request = Request.Builder().url(url).get().build()
				httpClient.newCall(request).execute().use { response ->
					when {
						rowGoneOn(response.code) -> {
							deleteHomeCache("section-$playlistId.json")
							SectionFetch(emptyList(), SectionSource.GONE)
						}
						!response.isSuccessful -> savedSection(playlistId)
						else -> {
							val body = response.body?.string()
							if (body == null) savedSection(playlistId) else {
								val result = json.decodeFromString<BaseItemDtoQueryResult>(body)
								Timber.d("Tentacle section '$playlistId': ${result.items.size} items")
								if (result.items.isNotEmpty()) writeHomeCache("section-$playlistId.json", body)
								SectionFetch(result.items.take(maxRowItems), SectionSource.SERVER)
							}
						}
					}
				}
			} catch (e: kotlin.coroutines.cancellation.CancellationException) {
				throw e
			} catch (e: java.io.IOException) {
				// A timeout or refused connection (a saturated or restarting server): one line,
				// not a stack trace per row.
				Timber.w("Tentacle row $playlistId: ${e.javaClass.simpleName} (${e.message}), using its saved copy")
				savedSection(playlistId)
			} catch (e: Exception) {
				Timber.e(e, "Failed to fetch Tentacle section items for $playlistId")
				savedSection(playlistId)
			}
		}
	}

	private fun savedSection(playlistId: String): SectionFetch {
		val items = try {
			readHomeCache("section-$playlistId.json")
				?.let { json.decodeFromString<BaseItemDtoQueryResult>(it).items.take(maxRowItems) }
				.orEmpty()
		} catch (_: Exception) {
			emptyList()
		}
		return SectionFetch(items, SectionSource.SAVED_COPY)
	}

	/** Items for one home row (the server's, or its saved copy when the server did not answer). */
	suspend fun getSectionItems(playlistId: String): List<BaseItemDto> = fetchSectionItems(playlistId).items

	/**
	 * Fetch hero/spotlight items with full image data.
	 */
	suspend fun getHeroItems(): List<BaseItemDto> = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleHome/Hero")
			val request = Request.Builder().url(url).get().build()
			val response = httpClient.newCall(request).execute()

			if (!response.isSuccessful) {
				response.close()
				return@withContext emptyList()
			}

			val body = response.body?.string() ?: return@withContext emptyList()
			response.close()

			val result = json.decodeFromString<BaseItemDtoQueryResult>(body)
			Timber.d("Tentacle hero: ${result.items.size} items")
			if (result.items.isNotEmpty()) writeHomeCache("hero.json", body)
			else deleteHomeCache("hero.json") // Hero disabled/empty — don't render a ghost hero next launch
			result.items
		} catch (e: Exception) {
			Timber.e(e, "Failed to fetch Tentacle hero items")
			emptyList()
		}
	}

	/**
	 * Fetch discover sections (trending, popular, coming soon, etc.) from Tentacle.
	 * These are TMDB-sourced items, not Jellyfin library items.
	 */
	suspend fun getDiscoverSections(): List<DiscoverSection> = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/Items")
			val request = Request.Builder().url(url).get().build()
			val response = httpClient.newCall(request).execute()

			if (!response.isSuccessful) {
				noteDiscoverHttp(response.code)
				response.close()
				return@withContext emptyList()
			}

			val body = response.body?.string() ?: return@withContext emptyList()
			response.close()

			val result = json.decodeFromString<DiscoverResponse>(body)
			noteDiscover(result.error, result.message)
			result.sections
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch Tentacle discover sections")
			noteDiscoverUnreachable()
			emptyList()
		}
	}

	// ── Discover browse: New on Streaming, Genres, From My Lists ─────────────
	// These mirror the Jellyfin-web/plugin Discover pickers. Each returns the
	// same DiscoverItem shape as the base sections, so DiscoverCard/detail reuse.

	/** GET a Discover endpoint shaped {"items": [...]} and return the items. */
	private suspend fun fetchDiscoverItems(path: String, extraQuery: String = ""): List<DiscoverItem> =
		withContext(Dispatchers.IO) {
			try {
				val url = buildUrl(path) + extraQuery
				val request = Request.Builder().url(url).get().build()
				val response = httpClient.newCall(request).execute()
				if (!response.isSuccessful) {
					noteDiscoverHttp(response.code)
					response.close()
					return@withContext emptyList()
				}
				val body = response.body?.string() ?: return@withContext emptyList()
				response.close()
				val result = json.decodeFromString<DiscoverSearchResponse>(body)
				noteDiscover(result.error, result.message)
				result.items
			} catch (e: kotlinx.coroutines.CancellationException) {
				throw e
			} catch (e: Exception) {
				Timber.w(e, "Failed to fetch discover items from $path")
				noteDiscoverUnreachable()
				emptyList()
			}
		}

	/** Streaming services offered on the "New on Streaming" picker. */
	suspend fun getStreamingProviders(): List<StreamingProvider> = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/Providers")
			val request = Request.Builder().url(url).get().build()
			val response = httpClient.newCall(request).execute()
			if (!response.isSuccessful) {
				response.close()
				return@withContext emptyList()
			}
			val body = response.body?.string() ?: return@withContext emptyList()
			response.close()
			val result = json.decodeFromString<ProvidersResponse>(body)
			if (!result.error.isNullOrBlank()) noteDiscover(result.error, result.message)
			result.providers
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch streaming providers")
			emptyList()
		}
	}

	/** Recently released titles on a streaming service, newest first. */
	suspend fun getNewOnStreaming(providerSlug: String, type: String): List<DiscoverItem> =
		fetchDiscoverItems("/TentacleDiscover/Streaming", "&provider=$providerSlug&type=$type")

	/** TMDB genre list for the genre picker. */
	suspend fun getDiscoverGenres(type: String): List<DiscoverGenre> = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/Genres") + "&type=$type"
			val request = Request.Builder().url(url).get().build()
			val response = httpClient.newCall(request).execute()
			if (!response.isSuccessful) {
				response.close()
				return@withContext emptyList()
			}
			val body = response.body?.string() ?: return@withContext emptyList()
			response.close()
			json.decodeFromString<GenresResponse>(body).genres
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch discover genres")
			emptyList()
		}
	}

	/** Titles in a genre. mode = "top_rated" (all-time best) or "new" (recent). */
	suspend fun getByGenre(genreId: Int, type: String, mode: String): List<DiscoverItem> =
		fetchDiscoverItems("/TentacleDiscover/Genre", "&genre_id=$genreId&type=$type&mode=$mode")

	/** Active list subscriptions for the "From My Lists" picker. */
	suspend fun getDiscoverLists(type: String): List<DiscoverList> = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/Lists") + "&type=$type"
			val request = Request.Builder().url(url).get().build()
			val response = httpClient.newCall(request).execute()
			if (!response.isSuccessful) {
				response.close()
				return@withContext emptyList()
			}
			val body = response.body?.string() ?: return@withContext emptyList()
			response.close()
			json.decodeFromString<ListsResponse>(body).lists
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch discover lists")
			emptyList()
		}
	}

	/** Missing (not-in-library) items from one list, or "all" lists mixed. */
	suspend fun getListMissing(listId: String, type: String): List<DiscoverItem> =
		fetchDiscoverItems("/TentacleDiscover/ListMissing", "&list_id=$listId&type=$type")

	/**
	 * Search TMDB for movies/series via Tentacle. A failure comes back as
	 * [DiscoverSearchOutcome.Failed] for the Search tab to judge (it keeps the titles it already
	 * shows); it does not touch [discoverUnavailable], so a search typed past can't leave its
	 * error on the Discover tab.
	 *
	 * Cancelling the caller (a newer query) also cancels the HTTP call, so the server stops
	 * working on a prefix the user already typed past.
	 */
	suspend fun searchDiscover(query: String, type: String = "all"): DiscoverSearchOutcome = withContext(Dispatchers.IO) {
		try {
			val encodedQuery = java.net.URLEncoder.encode(query, "UTF-8")
			val baseUrl = buildUrl("/TentacleDiscover/Search")
			val url = "$baseUrl&q=$encodedQuery&type=$type"
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).executeCancellable { response ->
				if (!response.isSuccessful) {
					DiscoverSearchOutcome.Failed(discoverHttpProblem(response.code))
				} else {
					val body = response.body?.string()
					if (body == null) {
						DiscoverSearchOutcome.Found(emptyList())
					} else {
						val result = json.decodeFromString<DiscoverSearchResponse>(body)
						val problem = discoverProblem(result.error, result.message)
						if (problem != null) DiscoverSearchOutcome.Failed(problem)
						else DiscoverSearchOutcome.Found(discoverSearchCards(result.items))
					}
				}
			}
		} catch (e: kotlinx.coroutines.CancellationException) {
			throw e
		} catch (e: Exception) {
			// A cancelled call fails with IOException("Canceled"): that is the newer query
			// taking over, not a failure to report.
			ensureActive()
			Timber.w(e, "Failed to search discover for '$query'")
			DiscoverSearchOutcome.Failed(DISCOVER_UNREACHABLE)
		}
	}

	/**
	 * [Call.execute] that the calling coroutine's cancellation cancels on the wire (a plain
	 * execute() keeps blocking an IO thread, and the server keeps working, until it answers).
	 * [read] runs on the response before the watcher is stopped, so the body is read whole.
	 * execute(), not enqueue(): the shared client's dispatcher allows 5 async calls per host,
	 * and Jellyfin image loads would queue this search behind them.
	 */
	private suspend fun <T> Call.executeCancellable(read: (Response) -> T): T = coroutineScope {
		val call = this@executeCancellable
		val watcher = launch {
			try {
				awaitCancellation()
			} finally {
				call.cancel()
			}
		}
		try {
			call.execute().use(read)
		} finally {
			watcher.cancel()
		}
	}

	/**
	 * Fetch full detail for a single discover item.
	 * Uses TMDB detail for items with tmdbId, or TVDB detail via Sonarr for TVDB-only items.
	 */
	suspend fun getDiscoverDetail(mediaType: String, tmdbId: Int, tvdbId: Int = 0): DiscoverDetail? = withContext(Dispatchers.IO) {
		try {
			val url = if (tmdbId > 0) {
				buildUrl("/TentacleDiscover/Detail/$mediaType/$tmdbId")
			} else {
				buildUrl("/TentacleDiscover/DetailTvdb/$tvdbId")
			}
			val request = Request.Builder().url(url).get().build()
			val response = httpClient.newCall(request).execute()

			if (!response.isSuccessful) {
				response.close()
				return@withContext null
			}

			val body = response.body?.string() ?: return@withContext null
			response.close()

			json.decodeFromString<DiscoverDetail>(body)
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch discover detail for $mediaType tmdb:$tmdbId tvdb:$tvdbId")
			null
		}
	}

	/**
	 * Get Radarr quality profiles.
	 */
	suspend fun getRadarrProfiles(): List<QualityProfile> = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/RadarrProfiles")
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@withContext emptyList()
				val body = response.body?.string() ?: return@withContext emptyList()
				json.decodeFromString<List<QualityProfile>>(body)
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch Radarr profiles")
			emptyList()
		}
	}

	/**
	 * Get Sonarr quality profiles.
	 */
	suspend fun getSonarrProfiles(): List<QualityProfile> = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/SonarrProfiles")
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@withContext emptyList()
				val body = response.body?.string() ?: return@withContext emptyList()
				json.decodeFromString<List<QualityProfile>>(body)
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch Sonarr profiles")
			emptyList()
		}
	}

	/**
	 * Add a movie to Radarr via Tentacle.
	 */
	/**
	 * [qualityProfileId] is the profile the user picked, sent as `quality_profile_override`;
	 * null leaves the choice to the server's default. The server ignores the older
	 * `quality_profile_id` since jellyfin-tentacle #231, so a pick sent that way was lost (#61).
	 */
	suspend fun addToRadarr(tmdbId: Int, qualityProfileId: Int? = null, betterCopy: Boolean = false): AddResult = gatedAdd("radarr", tmdbId, 0) { withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/AddToRadarr")
			val jsonBody = buildString {
				append("""{"tmdb_ids":[$tmdbId]""")
				if (qualityProfileId != null) append(""","quality_profile_override":$qualityProfileId""")
				// "Get a better copy" (server #906): the download then replaces the stream and is kept.
				if (betterCopy) append(""","better_copy":true""")
				append("}")
			}
			// Don't log the URL — it carries the api_key/access token in query params.
			Timber.d("addToRadarr: POST tmdb:$tmdbId")
			val requestBody = jsonBody.toRequestBody("application/json".toMediaType())
			val request = Request.Builder().url(url).post(requestBody).build()
			addClient.newCall(request).execute().use { response ->
				val body = response.body?.string() ?: return@withContext AddResult(error = "Empty response")

				Timber.d("addToRadarr: HTTP ${response.code} body=$body")

				if (!response.isSuccessful) {
					return@withContext AddResult(error = errorReason(response.code, body))
				}

				val result = json.decodeFromString<AddResult>(body)
				Timber.d("addToRadarr: parsed result added=${result.added} exists=${result.alreadyExists} failed=${result.failed} error=${result.error}")
				result
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to add tmdb:$tmdbId to Radarr")
			AddResult(error = e.message ?: "Unknown error")
		}
	} }

	/**
	 * Add a series to Sonarr via Tentacle.
	 */
	suspend fun addToSonarr(tmdbId: Int, qualityProfileId: Int? = null, tvdbId: Int = 0): AddResult = gatedAdd("sonarr", tmdbId, tvdbId) { withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/AddToSonarr")
			val jsonBody = buildString {
				if (tmdbId > 0) {
					append("""{"tmdb_ids":[$tmdbId]""")
				} else {
					append("""{"tvdb_ids":[$tvdbId]""")
				}
				if (qualityProfileId != null) append(""","quality_profile_override":$qualityProfileId""")
				append("}")
			}
			val requestBody = jsonBody.toRequestBody("application/json".toMediaType())
			val request = Request.Builder().url(url).post(requestBody).build()
			addClient.newCall(request).execute().use { response ->
				val body = response.body?.string() ?: return@withContext AddResult(error = "Empty response")

				if (!response.isSuccessful) {
					return@withContext AddResult(error = errorReason(response.code, body))
				}

				json.decodeFromString<AddResult>(body)
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to add tmdb:$tmdbId tvdb:$tvdbId to Sonarr")
			AddResult(error = e.message ?: "Unknown error")
		}
	} }

	/**
	 * Find a Jellyfin library item by searching for its title.
	 * Returns the item UUID if found, null otherwise.
	 */
	/**
	 * Open an owned title: prefer the id the server resolved by TMDB id (exact),
	 * confirm the signed-in user can open it, else fall back to the title search.
	 */
	suspend fun resolveOwnedItem(
		mediaType: String,
		tmdbId: Int,
		title: String,
		year: String,
		knownId: String? = null,
	): java.util.UUID? {
		val raw = knownId ?: if (tmdbId > 0) getDiscoverDetail(mediaType, tmdbId)?.jellyfinItemId else null
		// Tentacle returns Jellyfin's dashless 32-hex form; java.util.UUID.fromString rejects it.
		val id = org.jellyfin.androidtv.util.UUIDUtils.parseUUID(raw)
		if (id != null) {
			val visible = withContext(Dispatchers.IO) {
				runCatching { api.userLibraryApi.getItem(itemId = id).content }.isSuccess
			}
			if (visible) return id
		}
		return findJellyfinItem(title, year, mediaType)
	}

	suspend fun findJellyfinItem(title: String, year: String, mediaType: String): java.util.UUID? = withContext(Dispatchers.IO) {
		try {
			val itemKind = if (mediaType == "series") BaseItemKind.SERIES else BaseItemKind.MOVIE
			val request = GetItemsRequest(
				searchTerm = title,
				includeItemTypes = setOf(itemKind),
				recursive = true,
				limit = 5,
			)
			val result = api.itemsApi.getItems(request).content
			val items = result.items

			// Only return an unambiguous exact title (+ year) match. Falling back to the
			// first search result risks navigating to the wrong item, so return null instead
			// and let the caller handle "not found".
			val match = items.firstOrNull { item ->
				val itemTitle = item.name.orEmpty()
				val itemYear = item.productionYear?.toString() ?: ""
				itemTitle.equals(title, ignoreCase = true) && (year.isEmpty() || itemYear == year)
			}

			match?.id
		} catch (e: Exception) {
			Timber.w(e, "Failed to find Jellyfin item for '$title'")
			null
		}
	}

	/**
	 * Reorder Tentacle home screen sections.
	 * Sends the new playlist ID order to the server via the C# plugin proxy.
	 */
	suspend fun reorderSections(playlistIds: List<String>): Boolean = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleHome/Reorder")
			val orderJson = playlistIds.joinToString(",") { "\"$it\"" }
			val jsonBody = """{"order":[$orderJson]}"""
			val requestBody = jsonBody.toRequestBody("application/json".toMediaType())
			val request = Request.Builder().url(url).post(requestBody).build()
			val response = httpClient.newCall(request).execute()
			val success = response.isSuccessful
			response.close()
			if (success) Timber.i("Tentacle sections reordered successfully")
			else Timber.w("Tentacle reorder failed: HTTP ${response.code}")
			success
		} catch (e: Exception) {
			Timber.w(e, "Failed to reorder Tentacle sections")
			false
		}
	}

	/**
	 * Fetch all available playlists from Tentacle (for hero picker, etc.).
	 */
	suspend fun getAvailablePlaylists(): List<TentaclePlaylist> = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleHome/Playlists")
			val request = Request.Builder().url(url).get().build()
			val response = httpClient.newCall(request).execute()

			if (!response.isSuccessful) {
				response.close()
				return@withContext emptyList()
			}

			val body = response.body?.string() ?: return@withContext emptyList()
			response.close()

			val result = json.decodeFromString<TentaclePlaylistsResponse>(body)
			result.playlists
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch Tentacle playlists")
			emptyList()
		}
	}

	/**
	 * Get the current hero config (which playlist is set as hero).
	 */
	suspend fun getHeroConfig(): TentacleHeroConfig? = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleHome/HeroConfig")
			val request = Request.Builder().url(url).get().build()
			val response = httpClient.newCall(request).execute()

			if (!response.isSuccessful) {
				response.close()
				return@withContext null
			}

			val body = response.body?.string() ?: return@withContext null
			response.close()

			val result = json.decodeFromString<TentacleHeroConfig>(body)
			writeHomeCache("heroconfig.json", body)
			result
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch hero config")
			null
		}
	}

	/**
	 * Fetch the toolbar button config.
	 *
	 * Returns null on a fetch FAILURE (network error, non-200) so the caller can
	 * fall back to the default button set instead of rendering an empty toolbar.
	 * Returns an actual (possibly empty) list only when the plugin responds successfully,
	 * so a genuinely-empty config is honoured.
	 */
	suspend fun getToolbarConfig(): List<ToolbarButton>? = fetchToolbar()?.buttons

	/**
	 * This session's last toolbar answer: a new screen's navbar starts from it, and asks again only
	 * when the home version moved (M9). Cleared on a profile switch.
	 */
	@Volatile
	var lastToolbar: ToolbarResponse? = null
		private set

	/** The toolbar answer with its home version; null on a fetch failure (see [getToolbarConfig]). */
	suspend fun fetchToolbar(): ToolbarResponse? = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleHome/Toolbar")
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@withContext null
				val body = response.body?.string() ?: return@withContext null
				val result = json.decodeFromString<ToolbarResponse>(body)
				_cardPreviewPolicy.value = result.cardPreviews
				lastToolbar = result
				result
			}
		} catch (e: Exception) {
			warnPollFailed("Failed to fetch toolbar config", e)
			null
		}
	}

	/**
	 * Clear all plugin-side caches (home config, playlist items, discover, etc.)
	 * so subsequent fetches return fresh data.
	 */
	suspend fun refreshPluginCache() = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/Tentacle/Refresh")
			val request = Request.Builder().url(url)
				.post("".toRequestBody(null))
				.build()
			val response = httpClient.newCall(request).execute()
			response.close()
			Timber.d("Plugin cache refresh: ${response.code}")
		} catch (e: Exception) {
			Timber.w(e, "Failed to refresh plugin cache")
		}
	}

	/**
	 * Set the hero playlist. Pass empty string to disable hero.
	 */
	suspend fun setHeroPlaylist(playlistId: String): Boolean = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleHome/Hero")
			val jsonBody = """{"playlist_id":"$playlistId"}"""
			val requestBody = jsonBody.toRequestBody("application/json".toMediaType())
			val request = Request.Builder().url(url).post(requestBody).build()
			val response = httpClient.newCall(request).execute()
			val success = response.isSuccessful
			response.close()
			if (success) Timber.i("Hero playlist set to: ${playlistId.ifEmpty { "(disabled)" }}")
			else Timber.w("Failed to set hero playlist: HTTP ${response.code}")
			success
		} catch (e: Exception) {
			Timber.w(e, "Failed to set hero playlist")
			false
		}
	}

	/**
	 * Notify Tentacle that an item was deleted from Jellyfin, so it can remove the DB record.
	 */
	suspend fun deleteLibraryItem(mediaType: String, tmdbId: Int, jellyfinItemId: String? = null): DeleteOutcome = withContext(Dispatchers.IO) {
		try {
			var url = buildUrl("/TentacleDiscover/LibraryItem/$mediaType/$tmdbId")
			if (jellyfinItemId != null) url += "&jellyfinItemId=$jellyfinItemId"
			val request = Request.Builder().url(url).delete().build()
			httpClient.newCall(request).execute().use { response ->
				val outcome = deleteOutcome(response.code, response.body?.string())
				if (outcome == DeleteOutcome.Deleted) Timber.i("Deleted $mediaType $tmdbId from Tentacle DB")
				else Timber.w("Failed to delete from Tentacle: HTTP ${response.code}")
				outcome
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to delete from Tentacle DB")
			DeleteOutcome.Unreachable
		}
	}

	/**
	 * "Wrong movie": the provider's stream is a different film than its label.
	 * Tentacle blocks that stream and removes the copy (admin only).
	 */
	suspend fun reportWrongMovie(tmdbId: Int): ArrActionResult = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/WrongMatch/movie/$tmdbId")
			val request = Request.Builder().url(url).post("{}".toRequestBody("application/json".toMediaType())).build()
			httpClient.newCall(request).execute().use { response ->
				val body = response.body?.string().orEmpty()
				val parsed = runCatching { json.decodeFromString<ArrActionResult>(body) }.getOrNull() ?: ArrActionResult()
				if (response.isSuccessful) parsed.copy(ok = true)
				else parsed.copy(ok = false, detail = parsed.detail ?: "HTTP ${response.code}")
			}
		} catch (e: Exception) {
			Timber.w(e, "Wrong-movie report failed for tmdb:$tmdbId")
			ArrActionResult(ok = false, detail = "Can't reach the server right now.")
		}
	}

	/** Films a mislabelled IPTV movie might really be, best first (admin). */
	suspend fun fixMatchSuggestions(tmdbId: Int): FixMatchSuggestions? = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/FixMatch/movie/$tmdbId/Suggestions")
			httpClient.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
				if (!response.isSuccessful) return@withContext null
				json.decodeFromString<FixMatchSuggestions>(response.body?.string() ?: return@withContext null)
			}
		} catch (e: Exception) {
			Timber.w(e, "Fix-match suggestions failed for tmdb:$tmdbId")
			null
		}
	}

	// Grabbing stills seeks into the provider stream a few times: allow for it.
	private val framesClient: OkHttpClient by lazy {
		httpClient.newBuilder()
			.readTimeout(100, java.util.concurrent.TimeUnit.SECONDS)
			.callTimeout(110, java.util.concurrent.TimeUnit.SECONDS)
			.build()
	}

	/** A few stills from a movie's stream, for when the admin can't tell which film it is. */
	suspend fun fixMatchFrames(tmdbId: Int): FixMatchFrames = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/FixMatch/movie/$tmdbId/Frames")
			framesClient.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
				val body = response.body?.string().orEmpty()
				val parsed = runCatching { json.decodeFromString<FixMatchFrames>(body) }.getOrNull() ?: FixMatchFrames()
				if (response.isSuccessful) parsed
				else parsed.copy(frames = emptyList(), detail = parsed.detail ?: "HTTP ${response.code}")
			}
		} catch (e: Exception) {
			Timber.w(e, "Fix-match frames failed for tmdb:$tmdbId")
			FixMatchFrames(detail = "Can't reach the server right now.")
		}
	}

	/** Move a mislabelled IPTV movie to the film it really is (admin). */
	suspend fun fixMatch(tmdbId: Int, newTmdbId: Int): ArrActionResult = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/FixMatch/movie/$tmdbId")
			val request = Request.Builder().url(url)
				.post("""{"tmdb_id":$newTmdbId}""".toRequestBody("application/json".toMediaType())).build()
			httpClient.newCall(request).execute().use { response ->
				val body = response.body?.string().orEmpty()
				val parsed = runCatching { json.decodeFromString<ArrActionResult>(body) }.getOrNull() ?: ArrActionResult()
				if (response.isSuccessful) parsed.copy(ok = true)
				else parsed.copy(ok = false, detail = parsed.detail ?: "HTTP ${response.code}")
			}
		} catch (e: Exception) {
			Timber.w(e, "Fix-match failed for tmdb:$tmdbId")
			ArrActionResult(ok = false, detail = "Can't reach the server right now.")
		}
	}

	/** Ask Radarr/Sonarr to search again for a title still in "Searching". */
	suspend fun arrSearchAgain(item: ActivitySearching): ArrActionResult = arrAction("ArrSearch", item)

	/**
	 * Remove a title still in "Searching" from Radarr/Sonarr, folder included (VOD folders kept).
	 * A show with episodes on disk is deleted whole only with [deleteDownloaded].
	 */
	suspend fun arrRemove(item: ActivitySearching, deleteDownloaded: Boolean = false): ArrActionResult =
		arrAction("ArrRemove", item, extra = if (deleteDownloaded) ""","delete_downloaded":true""" else "")

	/**
	 * Stop Sonarr looking for a show's missing episodes, [episodes] as "S01E02". Keeps downloads.
	 * For the whole card pass its labels and [episodeCount] (the card's count; its label list is
	 * capped at 50): the server never widens "all" past what the card counted, and without the
	 * labels it answers 409 once it no longer remembers the card (a restart, a day later).
	 */
	suspend fun arrStopMissing(item: ActivitySearching, episodes: List<String>?, episodeCount: Int? = null): ArrActionResult =
		arrAction("ArrStopMissing", item, extra = (episodes?.let { list ->
			""","episodes":[""" + list.joinToString(",") { "\"" + it.filter { c -> c.isLetterOrDigit() } + "\"" } + "]"
		} ?: "") + (episodeCount?.let { ""","episode_count":$it""" } ?: ""))

	// A release check waits on every indexer; allow for it. Longer than the plugin's own
	// 240 s for ArrCheck, so the app shows the plugin's answer rather than timing out first.
	private val checkClient: OkHttpClient by lazy {
		httpClient.newBuilder()
			.readTimeout(250, java.util.concurrent.TimeUnit.SECONDS)
			.callTimeout(260, java.util.concurrent.TimeUnit.SECONDS)
			.build()
	}

	/** Why hasn't this downloaded? Runs (or reuses) a release check. */
	suspend fun arrCheck(item: ActivitySearching, fresh: Boolean = false): ReleaseCheck = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/ArrCheck")
			val mediaType = if (item.mediaType == "series") "series" else "movie"
			val body = """{"media_type":"$mediaType","tmdb_id":${item.tmdbId},"tvdb_id":${item.tvdbId},"fresh":$fresh}"""
			val request = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())).build()
			checkClient.newCall(request).execute().use { response ->
				val text = response.body?.string().orEmpty()
				val parsed = runCatching { json.decodeFromString<ReleaseCheck>(text) }.getOrNull() ?: ReleaseCheck()
				if (response.isSuccessful) parsed else ReleaseCheck(detail = parsed.detail ?: "HTTP ${response.code}")
			}
		} catch (e: Exception) {
			Timber.w(e, "Release check failed")
			ReleaseCheck(detail = "Can't reach the server right now.")
		}
	}

	/** Download one release from a check (even one the profile rejected). */
	suspend fun arrGrab(item: ActivitySearching, release: ReleaseEntry): ArrActionResult =
		arrAction("ArrGrab", item, extra = ""","guid":${json.encodeToString(kotlinx.serialization.serializer<String>(), release.guid)},"indexer_id":${release.indexerId}""")

	/** "Bad copy? Get another one" for a movie, or one episode of a show. */
	suspend fun replaceCopy(mediaType: String, tmdbId: Int, season: Int? = null, episode: Int? = null): ArrActionResult =
		withContext(Dispatchers.IO) {
			try {
				val url = buildUrl("/TentacleDiscover/ReplaceCopy/$mediaType/$tmdbId")
				val body = if (season != null && episode != null) """{"season_number":$season,"episode_number":$episode}""" else "{}"
				val request = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())).build()
				checkClient.newCall(request).execute().use { response ->
					val text = response.body?.string().orEmpty()
					val parsed = runCatching { json.decodeFromString<ArrActionResult>(text) }.getOrNull() ?: ArrActionResult()
					if (response.isSuccessful) parsed.copy(ok = true)
					else parsed.copy(ok = false, detail = parsed.detail ?: "HTTP ${response.code}")
				}
			} catch (e: Exception) {
				Timber.w(e, "Replace copy failed")
				ArrActionResult(ok = false, detail = "Can't reach the server right now.")
			}
		}

	private suspend fun arrAction(action: String, item: ActivitySearching, extra: String = ""): ArrActionResult = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/$action")
			val mediaType = if (item.mediaType == "series") "series" else "movie"
			val jsonBody = """{"media_type":"$mediaType","tmdb_id":${item.tmdbId},"tvdb_id":${item.tvdbId}$extra}"""
			val request = Request.Builder().url(url).post(jsonBody.toRequestBody("application/json".toMediaType())).build()
			// The plugin gives these Radarr/Sonarr calls 4 minutes: on the 30 s client a slow
			// whole-show Remove said "Can't reach the server" while the delete carried on, and a
			// second press then got a 404 (#21).
			addClient.newCall(request).execute().use { response ->
				val body = response.body?.string().orEmpty()
				val parsed = runCatching { json.decodeFromString<ArrActionResult>(body) }.getOrNull() ?: ArrActionResult()
				if (response.isSuccessful) parsed.copy(ok = true)
				else parsed.copy(ok = false, detail = parsed.detail ?: "HTTP ${response.code}")
			}
		} catch (e: Exception) {
			Timber.w(e, "Tentacle $action failed")
			ArrActionResult(ok = false, detail = "Can't reach the server right now.")
		}
	}

	/**
	 * A call the app repeats on a timer failing on the network (the server restarting, the
	 * Wi-Fi dropping) is expected: one line, not a stack trace, or every poll during an outage
	 * logs the same "Caused by: SocketException" block again (#49). Anything else keeps its trace.
	 */
	private fun warnPollFailed(what: String, e: Exception) {
		if (e is java.io.IOException) Timber.w("$what: ${e.javaClass.simpleName}: ${e.message}")
		else Timber.w(e, what)
	}

	/**
	 * Fetch download activity (active downloads + unreleased items) from Tentacle.
	 */
	suspend fun getActivity(): ActivityResponse? = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/Activity")
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@withContext null
				val body = response.body?.string() ?: return@withContext null

				val result = json.decodeFromString<ActivityResponse>(body)
				// An answer carrying `error` is "could not ask", not "nothing downloading".
				if (result.error.isNullOrBlank()) _activityDownloadCount.value = result.downloads.size
				result
			}
		} catch (e: Exception) {
			warnPollFailed("Failed to fetch Tentacle activity", e)
			null
		}
	}

	/**
	 * Poll for new download notifications. Returns new unseen notifications
	 * and updates the pendingNotifications flow for UI consumption.
	 */
	suspend fun pollNotifications(): NotificationsResponse? = withContext(Dispatchers.IO) {
		val userId = userRepository.currentUser.value?.id
		try {
			val url = buildUrl("/TentacleDiscover/Notifications")
			val request = Request.Builder().url(url).get().build()
			val result = httpClient.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@withContext null
				val body = response.body?.string() ?: return@withContext null
				json.decodeFromString<NotificationsResponse>(body)
			}

			if (result.notificationsEnabled) {
				synchronized(knownNotificationIds) {
					// Asked for a profile that has since been switched away from: not this one's toasts.
					if (userRepository.currentUser.value?.id != userId) return@synchronized
					val fresh = result.notifications.filter { it.id !in knownNotificationIds }
					knownNotificationIds.addAll(fresh.map { it.id })
					if (fresh.isNotEmpty()) _pendingNotifications.update { it + fresh }
				}
			}
			result
		} catch (e: Exception) {
			warnPollFailed("Failed to poll Tentacle notifications", e)
			null
		}
	}

	/**
	 * Dismiss a notification after it's been shown as a toast.
	 */
	suspend fun dismissNotification(notificationId: Int) = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/Notifications/$notificationId/Dismiss")
			val request = Request.Builder().url(url).post("".toRequestBody()).build()
			httpClient.newCall(request).execute().close()
		} catch (e: Exception) {
			Timber.w(e, "Failed to dismiss notification $notificationId")
		}
	}

	/**
	 * Remove a notification from the pending queue (after toast is shown).
	 */
	fun consumeNotification(notificationId: Int) {
		_pendingNotifications.value = _pendingNotifications.value.filter { it.id != notificationId }
	}

	/**
	 * Fetch seasons for a series. Uses TVDB endpoint for TVDB-only items (tmdbId=0).
	 */
	suspend fun getSeasons(tmdbId: Int, tvdbId: Int = 0): SeasonsResponse? = withContext(Dispatchers.IO) {
		try {
			val path = if (tmdbId > 0) "/TentacleDiscover/Seasons/$tmdbId"
				else "/TentacleDiscover/SeasonsTvdb/$tvdbId"
			val url = buildUrl(path)
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@withContext null
				val body = response.body?.string() ?: return@withContext null
				json.decodeFromString<SeasonsResponse>(body)
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch seasons for tmdb:$tmdbId tvdb:$tvdbId")
			null
		}
	}

	/**
	 * Fetch episodes for a specific season. Uses TVDB endpoint for TVDB-only items (tmdbId=0).
	 */
	suspend fun getSeasonEpisodes(tmdbId: Int, seasonNumber: Int, tvdbId: Int = 0): List<TmdbEpisode> = withContext(Dispatchers.IO) {
		try {
			val path = if (tmdbId > 0) "/TentacleDiscover/Season/$tmdbId/$seasonNumber"
				else "/TentacleDiscover/SeasonTvdb/$tvdbId/$seasonNumber"
			val url = buildUrl(path)
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@withContext emptyList()
				val body = response.body?.string() ?: return@withContext emptyList()
				json.decodeFromString<SeasonEpisodesResponse>(body).episodes
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch episodes for tmdb:$tmdbId tvdb:$tvdbId season $seasonNumber")
			emptyList()
		}
	}

	/**
	 * Fetch Sonarr episode monitoring state for a series.
	 */
	suspend fun getSonarrEpisodes(tmdbId: Int): SonarrEpisodesResponse = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/SonarrEpisodes/$tmdbId")
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@withContext SonarrEpisodesResponse()
				val body = response.body?.string() ?: return@withContext SonarrEpisodesResponse()
				json.decodeFromString<SonarrEpisodesResponse>(body)
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch Sonarr episodes for tmdb:$tmdbId")
			SonarrEpisodesResponse()
		}
	}

	/**
	 * Fetch VOD episodes (existing .strm files on disk) for a series.
	 */
	suspend fun getVodEpisodes(tmdbId: Int): VodEpisodesResponse = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/VodEpisodes/$tmdbId")
			val request = Request.Builder().url(url).get().build()
			httpClient.newCall(request).execute().use { response ->
				if (!response.isSuccessful) return@withContext VodEpisodesResponse()
				val body = response.body?.string() ?: return@withContext VodEpisodesResponse()
				json.decodeFromString<VodEpisodesResponse>(body)
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to fetch VOD episodes for tmdb:$tmdbId")
			VodEpisodesResponse()
		}
	}

	/**
	 * Toggle follow/unfollow for a series (syncs with Sonarr monitorNewItems).
	 */
	suspend fun toggleFollow(tmdbId: Int, follow: Boolean): FollowResult = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/Follow/$tmdbId")
			val jsonBody = """{"follow":$follow}"""
			val requestBody = jsonBody.toRequestBody("application/json".toMediaType())
			val request = Request.Builder().url(url).post(requestBody).build()
			httpClient.newCall(request).execute().use { response ->
				val body = response.body?.string() ?: return@withContext FollowResult()
				if (!response.isSuccessful) return@withContext FollowResult()
				json.decodeFromString<FollowResult>(body)
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to toggle follow for tmdb:$tmdbId")
			FollowResult()
		}
	}

	/**
	 * Add a series to Sonarr with monitoring options and optional episode selection.
	 */
	suspend fun addToSonarrWithEpisodes(
		tmdbId: Int,
		qualityProfileId: Int? = null,
		monitor: String = "all",
		selectedEpisodes: List<SelectedEpisode>? = null,
		autoFollow: Boolean = true,
		tvdbId: Int = 0,
	): AddResult = gatedAdd("sonarr", tmdbId, tvdbId) { withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/AddToSonarr")
			val jsonBody = buildString {
				if (tmdbId > 0) {
					append("""{"tmdb_ids":[$tmdbId]""")
				} else {
					append("""{"tvdb_ids":[$tvdbId]""")
				}
				if (qualityProfileId != null) append(""","quality_profile_override":$qualityProfileId""")
				append(""","monitor":"$monitor"""")
				if (selectedEpisodes != null) {
					append(""","selected_episodes":[""")
					append(selectedEpisodes.joinToString(",") {
						"""{"season":${it.season},"episode":${it.episode}}"""
					})
					append("]")
				}
				// The server's field is monitor_new (auto_follow was silently dropped, so a
				// picked-episode add always ended up with Sonarr's "monitor new items" off).
				append(""","monitor_new":$autoFollow""")
				append("}")
			}
			Timber.d("addToSonarrWithEpisodes: POST body=$jsonBody")
			val requestBody = jsonBody.toRequestBody("application/json".toMediaType())
			val request = Request.Builder().url(url).post(requestBody).build()
			addClient.newCall(request).execute().use { response ->
				val body = response.body?.string() ?: return@withContext AddResult(error = "Empty response")
				if (!response.isSuccessful) return@withContext AddResult(error = errorReason(response.code, body))
				json.decodeFromString<AddResult>(body)
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to add tmdb:$tmdbId tvdb:$tvdbId to Sonarr with episodes")
			AddResult(error = e.message ?: "Unknown error")
		}
	} }

	/**
	 * Manage episode monitoring for an existing Sonarr series.
	 */
	suspend fun manageEpisodes(tmdbId: Int, selectedEpisodes: List<SelectedEpisode>): ManageEpisodesResult = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/ManageEpisodes")
			val jsonBody = buildString {
				append("""{"tmdb_id":$tmdbId,"selected_episodes":[""")
				append(selectedEpisodes.joinToString(",") {
					"""{"season":${it.season},"episode":${it.episode}}"""
				})
				append("]}")
			}
			val requestBody = jsonBody.toRequestBody("application/json".toMediaType())
			val request = Request.Builder().url(url).post(requestBody).build()
			addClient.newCall(request).execute().use { response ->
				val body = response.body?.string() ?: return@withContext ManageEpisodesResult(error = "Empty response")
				if (!response.isSuccessful) return@withContext ManageEpisodesResult(error = errorReason(response.code, body))
				json.decodeFromString<ManageEpisodesResult>(body)
			}
		} catch (e: Exception) {
			Timber.w(e, "Failed to manage episodes for tmdb:$tmdbId")
			ManageEpisodesResult(error = e.message ?: "Unknown error")
		}
	}

	// Whether this user's adds wait for approval; asked once per session (reset with the user)
	@Volatile
	private var requestMode: RequestMode? = null

	/**
	 * Whether this user's Radarr/Sonarr adds wait for the admin's approval ("ask": the Discover
	 * buttons read "Request"). An older plugin (404) or a failure is "direct", the old labels.
	 */
	suspend fun getRequestMode(): RequestMode {
		requestMode?.let { return it }
		return withContext(Dispatchers.IO) {
			try {
				val url = buildUrl("/TentacleDiscover/RequestMode")
				probeClient.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
					val mode = parseRequestMode(response.code, response.body?.string())
					// A 5xx may pass: ask again next time. A 404 is an older plugin, for the session.
					if (response.isSuccessful || response.code == 404) requestMode = mode
					mode
				}
			} catch (e: Exception) {
				Timber.w(e, "Request mode unavailable")
				RequestMode.DIRECT
			}
		}
	}

	// FamilyStatus is a hint next to an error: never hold the screen for it
	private val statusClient: OkHttpClient by lazy {
		httpClient.newBuilder()
			.connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
			.readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
			.callTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
			.build()
	}

	/**
	 * The person's Skip intro / Skip credits choice from Tentacle (`/TentacleSubs/Prefs`), as this
	 * app's segment actions; null when it can't say (then the device's own setting stays).
	 */
	suspend fun getSkipChoice(): org.jellyfin.androidtv.ui.playback.segment.TentacleSkipChoice? =
		withContext(Dispatchers.IO) {
			try {
				statusClient.newCall(Request.Builder().url(buildUrl("/TentacleSubs/Prefs")).get().build()).execute().use { response ->
					if (!response.isSuccessful) null
					else org.jellyfin.androidtv.ui.playback.segment.tentacleSkipChoice(response.body?.string())
				}
			} catch (e: Exception) {
				Timber.d(e, "Skip choice unavailable")
				null
			}
		}

	/** The person's subtitle languages and when to show them (Tentacle → Subtitles & skipping); null if unknown. */
	suspend fun getSubtitlePrefs(): org.jellyfin.androidtv.ui.playback.SubtitlePrefs? = withContext(Dispatchers.IO) {
		try {
			statusClient.newCall(Request.Builder().url(buildUrl("/TentacleSubs/Prefs")).get().build()).execute().use { response ->
				if (!response.isSuccessful) null
				else org.jellyfin.androidtv.ui.playback.tentacleSubtitlePrefs(response.body?.string())
			}
		} catch (e: Exception) {
			Timber.d(e, "Subtitle choice unavailable")
			null
		}
	}

	/** Where Tentacle is with [itemId]'s subtitles (#251); null if unknown. */
	suspend fun getSubtitleStatus(itemId: java.util.UUID): org.jellyfin.androidtv.ui.playback.SubtitleStatus? =
		withContext(Dispatchers.IO) {
			try {
				statusClient.newCall(Request.Builder().url(buildUrl("/TentacleSubs/Status/$itemId")).get().build()).execute().use { response ->
					val body = response.body?.string()
					when {
						response.isSuccessful -> org.jellyfin.androidtv.ui.playback.tentacleSubtitleStatus(body)
						// Jellyfin's own 404 (no such route: a plugin older than this app) has no body
						response.code == 404 && body.isNullOrBlank() -> org.jellyfin.androidtv.ui.playback.SubtitleStatus(
							org.jellyfin.androidtv.ui.playback.SubtitleStatus.UNSUPPORTED, emptySet(),
						)
						else -> null
					}
				}
			} catch (e: Exception) {
				Timber.d(e, "Subtitle status unavailable")
				null
			}
		}

	/**
	 * A [language] subtitle for [itemId] from a subtitle site, lined up with the sound: the best
	 * one, or the next one after the one there ("Subtitles wrong? Get another"). Answers once it is
	 * in place, which can take minutes (Tentacle may read the title's sound first).
	 */
	suspend fun getAnotherSubtitle(itemId: java.util.UUID, language: String): SubtitleFetchResult {
		val call = try {
			val body = kotlinx.serialization.json.buildJsonObject { put("language", kotlinx.serialization.json.JsonPrimitive(language)) }.toString()
				.toRequestBody("application/json".toMediaType())
			subtitleClient.newCall(Request.Builder().url(buildUrl("/TentacleSubs/Another/$itemId")).post(body).build())
		} catch (e: Exception) {
			Timber.w(e, "Subtitle fetch not sent")
			return SubtitleFetchResult.FAILED
		}
		// Asynchronous, so leaving the player (the scope cancelled) cancels the call: it can wait minutes
		return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
			cont.invokeOnCancellation { call.cancel() }
			call.enqueue(object : okhttp3.Callback {
				override fun onFailure(call: Call, e: java.io.IOException) {
					if (!call.isCanceled()) Timber.w(e, "Subtitle fetch failed")
					if (cont.isActive) cont.resumeWith(Result.success(SubtitleFetchResult.FAILED))
				}

				override fun onResponse(call: Call, response: Response) {
					// Never leave the caller waiting: a body that can't be read is a failure
					val result = runCatching {
						response.use {
							when {
								it.isSuccessful -> SubtitleFetchResult.FOUND
								// Tentacle's "none found" carries a detail; Jellyfin's unknown-route 404 doesn't
								it.code == 404 && isTentacleAnswer(it.body?.string()) -> SubtitleFetchResult.NONE_FOUND
								else -> SubtitleFetchResult.FAILED
							}
						}
					}.getOrDefault(SubtitleFetchResult.FAILED)
					if (cont.isActive) cont.resumeWith(Result.success(result))
				}
			})
		}
	}

	// Tentacle answers a subtitle fetch once the file is in place (the plugin waits 20 min; a bit
	// longer here, so the plugin's answer decides)
	private val subtitleClient: OkHttpClient by lazy {
		httpClient.newBuilder()
			.callTimeout(22, java.util.concurrent.TimeUnit.MINUTES)
			.readTimeout(22, java.util.concurrent.TimeUnit.MINUTES)
			.build()
	}

	/** An answer from Tentacle itself (its errors carry a `detail`), not Jellyfin's bare 404. */
	private fun isTentacleAnswer(body: String?): Boolean = runCatching {
		(json.parseToJsonElement(body.orEmpty()) as? kotlinx.serialization.json.JsonObject)?.containsKey("detail") == true
	}.getOrDefault(false)

	/** Whether the Tentacle plugin answered on this server (no request: what is known now). */
	val isKnownAvailable: Boolean get() = isAvailable

	/** What is broken right now, in plain words per area (livetv, requests, library); null if unknown. */
	suspend fun getFamilyStatus(): FamilyStatus? = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/TentacleDiscover/FamilyStatus")
			statusClient.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
				parseFamilyStatus(response.code, response.body?.string())
			}
		} catch (e: Exception) {
			Timber.d(e, "Family status unavailable")
			null
		}
	}

	// The server may check the provider's account first: a few seconds, never longer
	private val problemClient: OkHttpClient by lazy {
		httpClient.newBuilder()
			.connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
			.readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
			.callTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
			.build()
	}

	/** Why [itemId]'s stream can't open, in plain words ([StreamProblem]); null when unknown or no answer. */
	suspend fun getStreamProblem(itemId: String): StreamProblem? = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl("/Tentacle/StreamProblem") + "&itemId=" + java.net.URLEncoder.encode(itemId, "UTF-8")
			problemClient.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
				parseStreamProblem(response.code, response.body?.string())
			}
		} catch (e: Exception) {
			Timber.d(e, "Stream problem unavailable")
			null
		}
	}

	/**
	 * May the guide play a live preview now ([LivePreviewAnswer]); null when there is no answer.
	 * [previewing]: this TV's own preview is running, so the server doesn't count it against itself.
	 */
	suspend fun getLivePreview(previewing: Boolean = false): LivePreviewAnswer? = withContext(Dispatchers.IO) {
		try {
			val url = buildUrl(LIVE_PREVIEW_PATH) + if (previewing) "&previewing=true" else ""
			statusClient.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
				parseLivePreview(response.code, response.body?.string())
			}
		} catch (e: Exception) {
			Timber.d(e, "Live preview answer unavailable")
			null
		}
	}

	/**
	 * Reset the availability cache (e.g. after server reconnect).
	 * Also clears per-user notification state so a switched-in user doesn't
	 * inherit the previous user's dedupe set or pending toasts.
	 */
	fun resetAvailabilityCache() {
		availabilityChecked = false
		isAvailable = false
		requestMode = null
		_activityDownloadCount.value = 0
		lastToolbar = null
		synchronized(knownNotificationIds) {
			knownNotificationIds.clear()
			_pendingNotifications.value = emptyList()
		}
	}

	/** Radarr/Sonarr adds still running from this app (a8/05); see [AddGate]. */
	val addGate = AddGate()

	/** The in-flight key of an add of this title for the signed-in user; null if nobody is signed in. */
	fun addKey(arr: String, tmdbId: Int, tvdbId: Int = 0): String? {
		val server = api.baseUrl?.trimEnd('/') ?: return null
		val userId = userRepository.currentUser.value?.id ?: return null
		return AddGate.key(server, userId.toString(), arr, tmdbId, tvdbId)
	}

	/** One add per title at a time: a second one while the first runs is refused, not sent. */
	private inline fun gatedAdd(arr: String, tmdbId: Int, tvdbId: Int, block: () -> AddResult): AddResult =
		addGate.withKey(addKey(arr, tmdbId, tvdbId), busy = { AddResult(detail = ALREADY_ADDING) }, block = block)

	private fun buildUrl(path: String): String {
		val baseUrl = api.baseUrl?.trimEnd('/') ?: throw IllegalStateException("API base URL not set")
		val userId = userRepository.currentUser.value?.id ?: throw IllegalStateException("User ID not set")
		val token = api.accessToken ?: throw IllegalStateException("Access token not set")
		return "$baseUrl$path?userId=$userId&api_key=$token"
	}
}

@Serializable
data class TentacleSectionsResponse(
	val enabled: Boolean = false,
	val sections: List<TentacleSection> = emptyList(),
	// Dashboard setting: combine Continue Watching + Next Up into one row
	val mergeContinueWatching: Boolean = false,
	/** The user's home version (plugin with live-settings catch-up); 0 from an older plugin. */
	val homeVersion: Long = 0,
)

/** What /TentacleHome/Sections answered. */
sealed interface SectionsAnswer {
	/** Tentacle's home is on: these sections. */
	data class On(val response: TentacleSectionsResponse) : SectionsAnswer

	/** A real answer that the home is off (or there is none): the client shows its own rows. */
	data class Off(val homeVersion: Long) : SectionsAnswer

	/** No answer (network, timeout, 5xx, plugin missing): keep what is shown. */
	data object Failed : SectionsAnswer
}

@Serializable
data class TentacleSection(
	val id: String = "",
	val type: String = "",
	val displayText: String = "",
	val playlistId: String? = null,
	val sectionId: String? = null,
	// "poster" (2:3) or "wide" (16:9), chosen per row in the dashboard. Some
	// content has no portrait artwork at all — a YouTube thumbnail in a poster
	// slot is cropped to a strip of its middle — so the row says which it wants.
	// On Now says "onnow" (its own card); empty from an older plugin's built-in rows.
	val shape: String = "",
	/** The row's item limit (plugin >= 2.267); 0 from an older plugin, meaning unknown. */
	val maxItems: Int = 0,
)

/**
 * Tentacle's own rows the plugin works out once for every client (2026-10-26): Continue
 * Watching (with next episodes), Next Up (the next episodes on their own row, 2026-10-30, while
 * Continue Watching's are off) and Recordings, by section id, and where their items are.
 * They are drawn like playlist rows, under a row id of their own ([TENTACLE_ROW_PREFIX]).
 * An older plugin sends no shape for "nextup": it stays Jellyfin's own Next Up row.
 */
internal val TENTACLE_LIST_ROWS = mapOf(
	"resumevideo" to "/TentacleHome/ContinueWatching",
	"nextup" to "/TentacleHome/NextUp",
	"recordings" to "/TentacleHome/Recordings",
)
const val TENTACLE_ROW_PREFIX = "tentacle-"

/**
 * The sections with Continue Watching and Recordings as rows (type "row", row id
 * "tentacle-<section>"), so they load, refresh in place and change shape like any playlist
 * row. Only from a plugin that serves them: it gives them a shape; an older plugin's
 * built-in sections stay as they are.
 */
fun TentacleSectionsResponse.withTentacleListRows(): TentacleSectionsResponse = copy(
	sections = sections.map { s ->
		if (s.type == "builtin" && s.sectionId in TENTACLE_LIST_ROWS && (s.shape == "poster" || s.shape == "wide")) {
			s.copy(type = "row", playlistId = TENTACLE_ROW_PREFIX + s.sectionId, sectionId = null)
		} else s
	},
)

/** Where a home row's items are: a playlist's, or one of Tentacle's own list rows. */
internal fun sectionItemsPath(playlistId: String): String =
	playlistId.takeIf { it.startsWith(TENTACLE_ROW_PREFIX) }
		?.let { TENTACLE_LIST_ROWS[it.removePrefix(TENTACLE_ROW_PREFIX)] }
		?: "/TentacleHome/Section/$playlistId"

/** Where a home row's items came from (see TentacleRepository.fetchSectionItems). */
enum class SectionSource { SERVER, SAVED_COPY, GONE }

/**
 * A home row's playlist is gone for this user only on the plugin's own answers for that:
 * 400 (bad playlist id), 403 (not the user's) and 404 (no such playlist)
 * (HomeScreenController.GetSection).
 */
internal fun rowGoneOn(code: Int): Boolean = code == 400 || code == 403 || code == 404

data class SectionFetch(val items: List<BaseItemDto>, val source: SectionSource)

@Serializable
data class QueryResultResponse(
	@SerialName("Items")
	val items: List<BaseItemDto> = emptyList(),
	@SerialName("TotalRecordCount")
	val totalRecordCount: Int = 0,
)

@Serializable
data class DiscoverResponse(
	val sections: List<DiscoverSection> = emptyList(),
	/** Set (with [message]) when the plugin could not ask Tentacle — see discoverUnavailable. */
	val error: String? = null,
	val message: String? = null,
)

@Serializable
data class DiscoverSection(
	val id: String = "",
	val title: String = "",
	val items: List<DiscoverItem> = emptyList(),
)

/**
 * Search results the app can show as Discover cards. For type "all" the server puts up to 20
 * Live TV channels first (`media_type` "channel", a channel id, no TMDB/TVDB id): as cards they
 * were labelled "Series", had no poster and opened a detail page that could not load.
 */
/** One Discover search's answer: its titles (maybe none), or why Tentacle could not be asked. */
sealed interface DiscoverSearchOutcome {
	data class Found(val items: List<DiscoverItem>) : DiscoverSearchOutcome
	data class Failed(val message: String) : DiscoverSearchOutcome
}

/** The line to show for a Discover answer's {error, message}; null when there was no error. */
internal fun discoverProblem(error: String?, message: String?): String? =
	if (error.isNullOrBlank()) null
	else message?.takeIf { it.isNotBlank() } ?: "Tentacle is unavailable right now."

internal fun discoverHttpProblem(code: Int): String =
	"The server answered with an error (HTTP $code). Try again in a moment."

internal const val DISCOVER_UNREACHABLE = "Can't reach the server right now. Try again in a moment."

internal fun discoverSearchCards(items: List<DiscoverItem>): List<DiscoverItem> =
	items.filter { it.mediaType != "channel" }

@Serializable
data class DiscoverItem(
	@SerialName("tmdb_id")
	val tmdbId: Int = 0,
	@SerialName("tvdb_id")
	val tvdbId: Int = 0,
	val title: String = "",
	val year: String = "",
	val overview: String = "",
	val rating: Double = 0.0,
	@SerialName("poster_path")
	val posterPath: String? = null,
	@SerialName("backdrop_path")
	val backdropPath: String? = null,
	@SerialName("media_type")
	val mediaType: String = "movie",
	@SerialName("in_library")
	val inLibrary: Boolean = false,
	val source: String? = null,
)

@Serializable
data class DiscoverDetail(
	@SerialName("tmdb_id")
	val tmdbId: Int = 0,
	@SerialName("tvdb_id")
	val tvdbId: Int = 0,
	val title: String = "",
	val year: String? = null,
	val overview: String = "",
	val runtime: Int? = null,
	val rating: Double = 0.0,
	@SerialName("vote_count")
	val voteCount: Int = 0,
	val genres: List<String> = emptyList(),
	@SerialName("poster_path")
	val posterPath: String? = null,
	@SerialName("backdrop_path")
	val backdropPath: String? = null,
	val tagline: String = "",
	val status: String = "",
	val cast: List<CastMember> = emptyList(),
	val directors: List<String> = emptyList(),
	@SerialName("media_type")
	val mediaType: String = "movie",
	// Series-specific fields (enriched by plugin from library endpoint)
	val following: Boolean? = null,
	@SerialName("series_status")
	val seriesStatus: String? = null,
	@SerialName("in_library")
	val inLibrary: Boolean = false,
	@SerialName("can_delete")
	val canDelete: Boolean = false,
	/** Admin + IPTV (VOD) movie: may report it as a different film than its label. */
	@SerialName("can_report_wrong")
	val canReportWrong: Boolean = false,
	/** "Bad copy? Get another one": a downloaded movie, or a show with downloaded episodes. */
	@SerialName("can_replace")
	val canReplace: Boolean = false,
	/** "Get a better copy" (server #906): a film that plays from a provider stream and has no download. */
	@SerialName("can_better_copy")
	val canBetterCopy: Boolean = false,
	/** "ask": this viewer's requests wait for an admin. */
	@SerialName("request_mode")
	val requestMode: String = "direct",
	val approver: String? = null,
	@SerialName("trailer_url")
	val trailerUrl: String? = null,
	val source: String? = null,
	// Exact Jellyfin item id, resolved server-side by TMDB id (server >= 2.241.0).
	@SerialName("jellyfin_item_id")
	val jellyfinItemId: String? = null,
)

@Serializable
data class CastMember(
	val name: String = "",
	val character: String = "",
)

@Serializable
data class DiscoverSearchResponse(
	val items: List<DiscoverItem> = emptyList(),
	val error: String? = null,
	val message: String? = null,
)

@Serializable
data class StreamingProvider(
	val slug: String = "",
	val name: String = "",
)

@Serializable
data class ProvidersResponse(
	val region: String = "",
	val providers: List<StreamingProvider> = emptyList(),
	val error: String? = null,
	val message: String? = null,
)

@Serializable
data class DiscoverGenre(
	val id: Int = 0,
	val name: String = "",
)

@Serializable
data class GenresResponse(
	val genres: List<DiscoverGenre> = emptyList(),
)

@Serializable
data class DiscoverList(
	val id: Int = 0,
	val name: String = "",
)

@Serializable
data class ListsResponse(
	val lists: List<DiscoverList> = emptyList(),
)

@Serializable
data class QualityProfile(
	val id: Int = 0,
	val name: String = "",
	/** The server's default profile for adds (sent since jellyfin-tentacle #231). */
	@SerialName("is_default")
	val isDefault: Boolean = false,
)

/**
 * The Add dialog's profile choices: null first (the server's default), then every profile.
 * The dialog starts on null, so only a profile the user picks is sent as an override (#61).
 */
fun qualityProfileChoices(profiles: List<QualityProfile>): List<Int?> =
	listOf<Int?>(null) + profiles.map { it.id }

/** The label for a choice from [qualityProfileChoices]. */
fun qualityProfileLabel(profiles: List<QualityProfile>, choice: Int?): String {
	if (choice == null) {
		val default = profiles.firstOrNull { it.isDefault }
		return if (default != null) "Default (${default.name})" else "Default profile"
	}
	return profiles.firstOrNull { it.id == choice }?.name ?: "Default profile"
}

/** Shown when the same title is added again while the first add is still running. */
const val ALREADY_ADDING = "Already being added. See Activity for progress."

@Serializable
data class AddResult(
	val added: Int = 0,
	@SerialName("already_exists")
	val alreadyExists: Int = 0,
	val failed: Int = 0,
	val error: String? = null,
	/** Plain-english reason the backend attaches to a failure, deduplicated
	 *  across titles. Shown instead of a bare "Failed to add", which left the
	 *  user with nothing to act on. */
	val detail: String? = null,
	/** Requests that wait for the admin's approval (a family member's add); `detail` says so. */
	val pending: Int = 0,
)

@Serializable
data class TentaclePlaylistsResponse(
	val playlists: List<TentaclePlaylist> = emptyList(),
)

@Serializable
data class TentaclePlaylist(
	val name: String = "",
	@SerialName("playlist_id")
	val playlistId: String = "",
)

@Serializable
data class TentacleHeroConfig(
	val enabled: Boolean = false,
	val playlistId: String = "",
	val displayName: String = "",
	val trailerAudio: Boolean = true,
	val itemCount: Int = 10,
	// Sent by plugin >= 2.267 (jellyfin-tentacle #209); older plugins leave the defaults.
	val sortBy: String = "",
	val sortOrder: String = "",
	val requireLogo: Boolean = false,
	val requireTrailer: Boolean = false,
) {
	/**
	 * Whether the hero shows the same things as [other]: a changed playlist, size, sort or
	 * filter means reload. Only the name and trailer audio are left out; comparing just
	 * enabled/playlist/size missed a sort or filter change until the app restarted (#53).
	 */
	fun sameContentAs(other: TentacleHeroConfig?): Boolean = other != null &&
		enabled == other.enabled && playlistId == other.playlistId && itemCount == other.itemCount &&
		sortBy == other.sortBy && sortOrder == other.sortOrder &&
		requireLogo == other.requireLogo && requireTrailer == other.requireTrailer
}

@Serializable
data class ToolbarButton(
	val id: String = "",
	val enabled: Boolean = true,
)

@Serializable
data class ToolbarResponse(
	val buttons: List<ToolbarButton> = emptyList(),
	/**
	 * Server-side card-previews policy: "all" | "local_only" | "off". Absent (an older
	 * plugin, per ignoreUnknownKeys) means "local_only": previews of local files, never of
	 * a provider stream, until an admin chooses otherwise (androidtv#47).
	 */
	val cardPreviews: String = "local_only",
	/** The user's home version (see [TentacleSectionsResponse.homeVersion]); 0 from an older plugin. */
	val homeVersion: Long = 0,
)

@Serializable
data class ActivityResponse(
	val downloads: List<ActivityDownload> = emptyList(),
	/** Requested titles the arrs are still looking for a release of (server #121). */
	val searching: List<ActivitySearching> = emptyList(),
	val unreleased: List<ActivityUnreleased> = emptyList(),
	@SerialName("recently_downloaded")
	val recentlyDownloaded: List<ActivityRecentlyDownloaded> = emptyList(),
	/** What in Radarr/Sonarr is stopping downloads (indexers, download client, disk). */
	val problems: List<ArrProblem> = emptyList(),
	/** Episodes of monitored shows airing this week. */
	@SerialName("coming_up")
	val comingUp: List<ActivityComingUp> = emptyList(),
	/** Set (with [message]) when the plugin could not ask Tentacle. */
	val error: String? = null,
	val message: String? = null,
	/**
	 * The server names whose items are someone else's ("for" on each). Older servers send none:
	 * then only Searching shows its `requested_by`.
	 */
	@SerialName("for_names")
	val forNames: Boolean = false,
)

@Serializable
data class FixMatchSuggestions(
	/** The stream's real length (Jellyfin's probe), when it has been played. */
	@SerialName("actual_minutes")
	val actualMinutes: Int? = null,
	/** Languages of the stream's audio tracks (Jellyfin's probe). */
	@SerialName("audio_languages")
	val audioLanguages: List<FixMatchLanguage> = emptyList(),
	val candidates: List<FixMatchCandidate> = emptyList(),
)

@Serializable
data class FixMatchLanguage(
	val code: String = "",
	val name: String = "",
)

@Serializable
data class FixMatchFrames(
	val frames: List<FixMatchFrame> = emptyList(),
	val detail: String? = null,
)

@Serializable
data class FixMatchFrame(
	@SerialName("at_minutes")
	val atMinutes: Int = 0,
	/** A JPEG as a data: URI. */
	val image: String = "",
)

@Serializable
data class FixMatchCandidate(
	@SerialName("tmdb_id")
	val tmdbId: Int = 0,
	val title: String = "",
	val year: String? = null,
	val runtime: Int? = null,
	@SerialName("poster_path")
	val posterPath: String? = null,
	@SerialName("runtime_matches")
	val runtimeMatches: Boolean = false,
	@SerialName("language_name")
	val languageName: String? = null,
	@SerialName("language_matches")
	val languageMatches: Boolean = false,
	@SerialName("in_library")
	val inLibrary: Boolean = false,
)

/** Result of search-again / remove: `message` on success, `detail` on failure. */
@Serializable
data class ArrActionResult(
	val ok: Boolean = false,
	val message: String? = null,
	val detail: String? = null,
	@SerialName("files_deleted")
	val filesDeleted: Boolean = false,
	/** Fix it removed this copy as a duplicate of a film already in the library. */
	val merged: Boolean = false,
)

/**
 * Whether "Fix it" took the item away. Only a copy removed as a duplicate (`merged`) is gone;
 * otherwise the same item stays and Jellyfin re-reads it as the right film (server #294), or a
 * library scan swaps it, so hiding it from the rows would lose a title that is still there.
 */
fun fixMatchRemovedItem(result: ArrActionResult): Boolean = result.ok && result.merged

@Serializable
data class ActivitySearching(
	@SerialName("tmdb_id")
	val tmdbId: Int = 0,
	@SerialName("tvdb_id")
	val tvdbId: Int = 0,
	val title: String = "",
	val year: String = "",
	@SerialName("poster_path")
	val posterPath: String? = null,
	@SerialName("media_type")
	val mediaType: String = "movie",
	/** "S01E03", or "S01E03 +2" when more episodes are outstanding. */
	val episode: String = "",
	/** ISO-8601 UTC time the title became wanted. */
	@SerialName("waiting_since")
	val waitingSince: String? = null,
	@SerialName("requested_by")
	val requestedBy: String? = null,
	/** Shows: how many aired episodes Sonarr is still looking for, and which (first 50). */
	@SerialName("missing_episodes")
	val missingEpisodes: Int = 0,
	@SerialName("missing_labels")
	val missingLabels: List<String> = emptyList(),
	/** Shows: episodes already downloaded — deleting the show would delete these. */
	@SerialName("episodes_on_disk")
	val episodesOnDisk: Int = 0,
	/** The last release check: why it hasn't downloaded (null until one ran). */
	val check: ReleaseCheckLine? = null,
	/** Whose it is, when it's someone else's and [ActivityResponse.forNames] is set. */
	@SerialName("for")
	val forName: String? = null,
	/** Set when the checks have found no release at all for days (server #907): "Not found yet". */
	@SerialName("not_found")
	val notFound: NotFoundLine? = null,
)

@Serializable
data class NotFoundLine(
	/** "Searched 4 times over 5 days. Nobody has uploaded it yet." */
	val line: String = "",
	val checks: Int = 0,
	val days: Int = 0,
)

@Serializable
data class ReleaseCheckLine(
	/** none | usable | delayed | rejected */
	val state: String = "",
	val short: String = "",
	val summary: String = "",
)

@Serializable
data class ArrProblem(
	val app: String = "",
	val kind: String = "",
	val level: String = "",
	val message: String = "",
)

@Serializable
data class ActivityComingUp(
	@SerialName("tmdb_id")
	val tmdbId: Int = 0,
	val title: String = "",
	val episode: String = "",
	@SerialName("episode_title")
	val episodeTitle: String = "",
	@SerialName("air_date_utc")
	val airDateUtc: String? = null,
	@SerialName("poster_path")
	val posterPath: String? = null,
	/** Whose it is, when it's someone else's and [ActivityResponse.forNames] is set. */
	@SerialName("for")
	val forName: String? = null,
)

/** Radarr/Sonarr's interactive search, summed up — and the releases to pick from. */
@Serializable
data class ReleaseCheck(
	val state: String = "",
	val short: String = "",
	val summary: String = "",
	val scope: String = "",
	@SerialName("checked_at")
	val checkedAt: String? = null,
	val releases: List<ReleaseEntry> = emptyList(),
	/** Set when the check failed. */
	val detail: String? = null,
)

@Serializable
data class ReleaseEntry(
	val title: String = "",
	val quality: String = "",
	@SerialName("size_bytes")
	val sizeBytes: Long = 0,
	val seeders: Int? = null,
	val protocol: String = "",
	val indexer: String = "",
	val languages: String = "",
	val rejected: Boolean = false,
	val reasons: List<String> = emptyList(),
	val guid: String = "",
	@SerialName("indexer_id")
	val indexerId: Int = 0,
)

@Serializable
data class ActivityRecentlyDownloaded(
	@SerialName("tmdb_id")
	val tmdbId: Int = 0,
	val title: String = "",
	val year: String = "",
	@SerialName("poster_path")
	val posterPath: String? = null,
	@SerialName("media_type")
	val mediaType: String = "movie",
	val episode: String = "",
	@SerialName("hours_remaining")
	val hoursRemaining: Int = 24,
	@SerialName("jellyfin_item_id")
	val jellyfinItemId: String = "",
	/** Whose it is, when it's someone else's and [ActivityResponse.forNames] is set. */
	@SerialName("for")
	val forName: String? = null,
)

@Serializable
data class ActivityDownload(
	@SerialName("tmdb_id")
	val tmdbId: Int = 0,
	val title: String = "",
	val year: String = "",
	@SerialName("poster_path")
	val posterPath: String? = null,
	@SerialName("media_type")
	val mediaType: String = "movie",
	val source: String = "",
	val status: String = "",
	val progress: Double = 0.0,
	@SerialName("size_remaining")
	val sizeRemaining: String = "",
	val eta: String = "",
	/** "7.1 MB/s" while it's really downloading, else "" (server #908). */
	val speed: String = "",
	val quality: String = "",
	val episode: String = "",
	/** Whose it is, when it's someone else's and [ActivityResponse.forNames] is set. */
	@SerialName("for")
	val forName: String? = null,
)

@Serializable
data class ActivityUnreleased(
	@SerialName("tmdb_id")
	val tmdbId: Int = 0,
	val title: String = "",
	val year: String = "",
	@SerialName("poster_path")
	val posterPath: String? = null,
	@SerialName("media_type")
	val mediaType: String = "movie",
	val source: String = "",
	@SerialName("release_date")
	val releaseDate: String = "",
	val status: String = "",
	/** Whose it is, when it's someone else's and [ActivityResponse.forNames] is set. */
	@SerialName("for")
	val forName: String? = null,
)

// --- Seasons & Episodes ---

@Serializable
data class SeasonsResponse(
	val title: String = "",
	val seasons: List<TmdbSeason> = emptyList(),
)

@Serializable
data class TmdbSeason(
	@SerialName("season_number")
	val seasonNumber: Int? = null,
	val name: String = "",
	@SerialName("episode_count")
	val episodeCount: Int = 0,
	@SerialName("air_date")
	val airDate: String? = null,
	@SerialName("poster_path")
	val posterPath: String? = null,
)

@Serializable
data class SeasonEpisodesResponse(
	val episodes: List<TmdbEpisode> = emptyList(),
)

@Serializable
data class TmdbEpisode(
	@SerialName("episode_number")
	val episodeNumber: Int = 0,
	val name: String = "",
	val overview: String = "",
	@SerialName("air_date")
	val airDate: String? = null,
	val runtime: Int? = null,
	@SerialName("still_path")
	val stillPath: String? = null,
)

@Serializable
data class SonarrEpisodesResponse(
	@SerialName("in_sonarr")
	val inSonarr: Boolean = false,
	@SerialName("sonarr_id")
	val sonarrId: Int? = null,
	val reason: String? = null,
	val episodes: List<SonarrEpisode> = emptyList(),
)

@Serializable
data class SonarrEpisode(
	val id: Int = 0,
	val seasonNumber: Int = 0,
	val episodeNumber: Int = 0,
	val monitored: Boolean = false,
	val hasFile: Boolean = false,
	val airDateUtc: String? = null,
)

@Serializable
data class VodEpisodesResponse(
	@SerialName("has_episodes")
	val hasEpisodes: Boolean = false,
	val episodes: Map<String, List<Int>> = emptyMap(),
)

@Serializable
data class FollowResult(
	val success: Boolean = false,
	val following: Boolean = false,
)

@Serializable
data class ManageEpisodesResult(
	val success: Boolean = false,
	val monitored: Int = 0,
	val searching: Int = 0,
	/** Why the request failed (client-side only; never sent by the server). */
	val error: String? = null,
)

data class SelectedEpisode(
	val season: Int,
	val episode: Int,
)

@Serializable
data class NotificationsResponse(
	val notifications: List<TentacleNotification> = emptyList(),
	@SerialName("notifications_enabled")
	val notificationsEnabled: Boolean = true,
)

@Serializable
data class TentacleNotification(
	val id: Int = 0,
	@SerialName("tmdb_id")
	val tmdbId: Int = 0,
	@SerialName("media_type")
	val mediaType: String = "movie",
	val title: String = "",
	val message: String = "",
	@SerialName("poster_path")
	val posterPath: String? = null,
	@SerialName("jellyfin_item_id")
	val jellyfinItemId: String? = null,
	@SerialName("created_at")
	val createdAt: String? = null,
	/** "download" (ready to watch), "request" or "problem"; servers before 1.12.1 send none. */
	val kind: String? = null,
	/** Whose it is, when it's someone else's (an admin following other people's requests). */
	@SerialName("for")
	val forName: String? = null,
)

/** What a subtitle fetch from Tentacle came to. */
enum class SubtitleFetchResult { FOUND, NONE_FOUND, FAILED }
