package io.weave.client.ui.update

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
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

    // The generic "latest" excludes prereleases and mixes Android, Windows and desktop.
    suspend fun latest(localVersion: String, localBuild: Int): Pair<Boolean, NextRelease?> =
        latest(localVersion, localBuild, NextRelease.ARM64)

    suspend fun latest(localVersion: String, localBuild: Int, abi: String): Pair<Boolean, NextRelease?> =
        withTimeoutOrNull(25_000L) {
            findLatest(localVersion, localBuild, abi) { page ->
                JSONArray(get("$api/releases?per_page=$PAGE_SIZE&page=$page"))
            }
        } ?: throw FeedFailure("NETWORK")

    internal suspend fun findLatest(
        localVersion: String,
        localBuild: Int,
        releasePage: suspend (Int) -> JSONArray,
    ): Pair<Boolean, NextRelease?> =
        findLatest(localVersion, localBuild, NextRelease.ARM64, releasePage)

    internal suspend fun findLatest(
        localVersion: String,
        localBuild: Int,
        abi: String,
        releasePage: suspend (Int) -> JSONArray,
    ): Pair<Boolean, NextRelease?> {
        if (!NextRelease.supportedAbi(abi)) throw FeedFailure("INVALID_FEED")
        val localTag = NextRelease.PREFIX + localVersion
        val releases = mutableMapOf<String, JSONObject>()
        val fields = arrayOf("tag_name", "draft", "prerelease", "assets")
        for (number in 1..MAX_PAGES) {
            val page = releasePage(number)
            if (page.length() > PAGE_SIZE) throw FeedFailure("INVALID_FEED")
            for (index in 0 until page.length()) {
                val entry = page.optJSONObject(index) ?: continue
                val tag = entry.optString("tag_name")
                if (!NextRelease.allowedTag(tag, localVersion) || NextRelease.compareTags(tag, localTag) < 0) continue
                if (tag !in releases) {
                    // Keep asset metadata without holding unrelated release notes in memory.
                    releases[tag] = JSONObject(entry, fields)
                }
            }
            // Releases can be published out of version order. Inspect all pages before deciding.
            if (page.length() < PAGE_SIZE) break
            if (number == MAX_PAGES) throw FeedFailure("INVALID_FEED")
        }

        var compatible = false
        val tags = releases.keys.sortedWith { a, b -> NextRelease.compareTags(b, a) }
        for (tag in tags) {
            val candidate = read(releases.getValue(tag), tag, localVersion, abi) ?: continue
            compatible = true
            if (candidate.upgrades(localVersion, localBuild)) return true to candidate
        }
        return compatible to null
    }

    internal fun read(page: JSONObject, tag: String, localVersion: String): NextRelease? =
        read(page, tag, localVersion, NextRelease.ARM64)

    internal fun read(page: JSONObject, tag: String, localVersion: String, abi: String): NextRelease? {
        if (!NextRelease.supportedAbi(abi)) throw FeedFailure("INVALID_FEED")
        if (page.getString("tag_name") != tag || page.getBoolean("draft")) return null
        val prerelease = page.getBoolean("prerelease")
        val assets = page.getJSONArray("assets")
        var found: NextRelease? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            if (asset.optString("state") != "uploaded") continue
            val parsed = NextRelease.parse(tag, false, prerelease, localVersion, asset.optString("name"),
                asset.optString("digest"), asset.optLong("size", -1), asset.optString("browser_download_url"), abi) ?: continue
            if (found != null) throw FeedFailure("INVALID_FEED")
            found = parsed
        }
        return found
    }

    private suspend fun get(url: String): String =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(Request.Builder().url(url)
                .header("Accept", "application/vnd.github+json").header("User-Agent", "Weave-Next-Update").build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { cont.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val value = response.use {
                            if (NextRelease.limited(it.code, it.header("X-RateLimit-Remaining"), it.header("Retry-After"))) {
                                throw FeedFailure("LIMITED")
                            }
                            if (it.code != 200) throw FeedFailure("NETWORK")
                            val source = it.body.source()
                            if (source.request(1_048_577L)) throw FeedFailure("INVALID_FEED")
                            source.readUtf8()
                        }
                        cont.resume(value)
                    } catch (e: IOException) { cont.resumeWithException(e) }
                }
            })
        }
}
