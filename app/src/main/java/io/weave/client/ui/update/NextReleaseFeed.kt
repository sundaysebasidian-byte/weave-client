package io.weave.client.ui.update

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

internal class FeedFailure(val status: String) : IOException(status)

internal object NextReleaseFeed {
    private const val api = "https://api.github.com/repos/${NextRelease.REPO}"
    internal const val PAGE_SIZE = 50
    internal const val MAX_PAGES = 20
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(12, TimeUnit.SECONDS).build()
    }

    private val scanner = ConditionalScanner()

    // The generic "latest" excludes prereleases and mixes Android, Windows and desktop.
    suspend fun latest(localVersion: String, localBuild: Int): Pair<Boolean, NextRelease?> =
        withTimeoutOrNull(25_000L) {
            scanner.latest(localVersion, localBuild) { number, validator ->
                get("$api/releases?per_page=$PAGE_SIZE&page=$number", validator)
            }
        } ?: throw FeedFailure("NETWORK")

    internal class ConditionalScanner {
        private val checkLock = Mutex()
        private val pageCache = ConditionalFeedPageCache<FeedPage>(capacity = 4)

        suspend fun latest(
            localVersion: String,
            localBuild: Int,
            fetch: suspend (number: Int, validator: String?) -> WirePage,
        ): Pair<Boolean, NextRelease?> = checkLock.withLock {
            pageCache.beginScope(localVersion)
            NextReleaseFeed.findProjectedLatest(localVersion, localBuild) { number ->
                pageCache.get(number) { validator ->
                    when (val response = fetch(number, validator)) {
                        is WirePage.Fresh -> {
                            val page = NextReleaseFeed.projectPage(localVersion, JSONArray(response.body))
                            ConditionalFeedPageCache.Reply.Fresh(
                                page, response.etag, page.cacheable(),
                            )
                        }
                        WirePage.Unchanged -> ConditionalFeedPageCache.Reply.Unchanged
                    }
                }
            }
        }
    }

    private class FeedPage(val length: Int, val entries: Map<String, JSONObject>) {
        // Keep only relevant public metadata, and bound retained memory even if a release
        // contains many assets. Oversized pages are still processed normally, never cached.
        fun cacheable(): Boolean {
            var characters = 0
            for (entry in entries.values) {
                characters += entry.toString().length
                if (characters > 16_384) return false
            }
            return true
        }
    }

    internal sealed interface WirePage {
        data class Fresh(val body: String, val etag: String?) : WirePage
        data object Unchanged : WirePage
    }

    internal suspend fun findLatest(
        localVersion: String,
        localBuild: Int,
        releasePage: suspend (Int) -> JSONArray,
    ): Pair<Boolean, NextRelease?> =
        findProjectedLatest(localVersion, localBuild) { number ->
            projectPage(localVersion, releasePage(number))
        }

    private fun projectPage(localVersion: String, page: JSONArray): FeedPage {
        if (page.length() > PAGE_SIZE) throw FeedFailure("INVALID_FEED")
        val localTag = NextRelease.PREFIX + localVersion
        val entries = mutableMapOf<String, JSONObject>()
        val fields = arrayOf("tag_name", "draft", "prerelease", "assets")
        for (index in 0 until page.length()) {
            val entry = page.optJSONObject(index) ?: continue
            val tag = entry.optString("tag_name")
            if (!NextRelease.allowedTag(tag, localVersion) || NextRelease.compareTags(tag, localTag) < 0) continue
            if (tag !in entries) {
                // Keep asset metadata without holding unrelated release notes in memory.
                entries[tag] = JSONObject(entry, fields)
            }
        }
        return FeedPage(page.length(), entries)
    }

    private suspend fun findProjectedLatest(
        localVersion: String,
        localBuild: Int,
        releasePage: suspend (Int) -> FeedPage,
    ): Pair<Boolean, NextRelease?> {
        val releases = mutableMapOf<String, JSONObject>()
        for (number in 1..MAX_PAGES) {
            val page = releasePage(number)
            for ((tag, entry) in page.entries) if (tag !in releases) releases[tag] = entry
            // Releases can be published out of version order. Inspect all pages before deciding,
            // including each conditional request. Never answer from cached pages after a failure.
            if (page.length < PAGE_SIZE) break
            if (number == MAX_PAGES) throw FeedFailure("INVALID_FEED")
        }

        var compatible = false
        val tags = releases.keys.sortedWith { a, b -> NextRelease.compareTags(b, a) }
        for (tag in tags) {
            val candidate = read(releases.getValue(tag), tag, localVersion) ?: continue
            compatible = true
            if (candidate.upgrades(localVersion, localBuild)) return true to candidate
        }
        return compatible to null
    }

    internal fun read(page: JSONObject, tag: String, localVersion: String): NextRelease? {
        if (page.getString("tag_name") != tag || page.getBoolean("draft")) return null
        val prerelease = page.getBoolean("prerelease")
        val assets = page.getJSONArray("assets")
        var found: NextRelease? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            if (asset.optString("state") != "uploaded") continue
            val parsed = NextRelease.parse(tag, false, prerelease, localVersion, asset.optString("name"),
                asset.optString("digest"), asset.optLong("size", -1), asset.optString("browser_download_url")) ?: continue
            if (found != null) throw FeedFailure("INVALID_FEED")
            found = parsed
        }
        return found
    }

    private suspend fun get(url: String, validator: String?): WirePage =
        suspendCancellableCoroutine { cont ->
            val request = Request.Builder().url(url)
                .header("Accept", "application/vnd.github+json").header("User-Agent", "Weave-Next-Update")
            if (validator != null) request.header("If-None-Match", validator)
            val call = client.newCall(request.build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { cont.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val value = response.use {
                            if (NextRelease.limited(it.code, it.header("X-RateLimit-Remaining"), it.header("Retry-After"))) {
                                throw FeedFailure("LIMITED")
                            }
                            if (it.code == 304) {
                                if (validator == null) throw FeedFailure("INVALID_FEED")
                                val returned = it.header("ETag")
                                if (returned != null && returned.removePrefix("W/") != validator.removePrefix("W/")) throw FeedFailure("INVALID_FEED")
                                WirePage.Unchanged
                            } else {
                                if (it.code != 200) throw FeedFailure("NETWORK")
                                val source = it.body.source()
                                if (source.request(1_048_577L)) throw FeedFailure("INVALID_FEED")
                                WirePage.Fresh(source.readUtf8(), it.header("ETag"))
                            }
                        }
                        cont.resume(value)
                    } catch (e: IOException) { cont.resumeWithException(e) }
                }
            })
        }
}
