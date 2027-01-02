package io.weave.client.ui.update

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Offline feed fixtures executed against the same Android JSON parser as production. */
class NextReleaseFeedTest {
    private val tag = "weave-next-v0.4.0-rc5"
    private val version = "0.4.0-rc4"
    private val apk = "Weave-Next-0.4.0-rc5-build111-arm64-v8a.apk"
    private fun asset(name: String = apk, state: String = "uploaded") = JSONObject().apply {
        put("name", name); put("state", state); put("size", 20_064_628L)
        put("digest", "sha256:eff1820ab8af53d58a3fb58a86f600dc80cf8f47dad635efee527b8757d91d53")
        put("browser_download_url", "https://github.com/${NextRelease.REPO}/releases/download/$tag/$name")
    }
    private fun page(vararg assets: JSONObject) = JSONObject().apply {
        put("draft",false); put("prerelease",true); put("tag_name",tag)
        put("assets", JSONArray().apply { assets.forEach { put(it) } })
    }

    @Test fun matchesOnlyTheUploadedNextArm64Apk() {
        val r = NextReleaseFeed.read(page(asset("other.exe"), asset(state = "new"), asset()), tag, version)
        assertEquals(111,r?.build)
        assertNull(NextReleaseFeed.read(page(asset()),"weave-next-v0.4.0",version))
        assertNull(NextReleaseFeed.read(page(asset()).put("draft",true),tag,version))
        assertNull(NextReleaseFeed.read(page(asset()),tag,"0.4.0"))
        assertNull(NextReleaseFeed.read(page(asset().put("browser_download_url","https://example.org/$apk")),tag,version))
        assertNull(NextReleaseFeed.read(page(asset().put("digest",JSONObject.NULL)),tag,version))
    }

    @Test fun skipsIncompleteUnrelatedAssets() {
        val incomplete = JSONObject().put("name", "other.exe").put("state", "uploaded")
        assertEquals(111, NextReleaseFeed.read(page(incomplete, asset()), tag, version)?.build)
    }

    @Test fun ignoresObsoleteReleasesAndKeepsSameVersionBuilds() = runBlocking {
        val releases = JSONArray().put(stable("0.3.0", 109)).put(page(asset()))
        val updated = NextReleaseFeed.findLatest("0.4.0-rc5", 110) { releases }
        assertEquals(true, updated.first)
        assertEquals(111, updated.second?.build)

        val current = NextReleaseFeed.findLatest("0.4.0-rc5", 111) { releases }
        assertEquals(true to null, current)
        val obsolete = NextReleaseFeed.findLatest("0.4.0-rc6", 112) { releases }
        assertEquals(false to null, obsolete)
    }

    @Test fun findsHighestSemverAcrossPagesWithIncompleteOrUnrelatedReleases() = runBlocking {
        val olderRelease = stable("0.4.22", 145)
        olderRelease.getJSONArray("assets").let { it.put(it.getJSONObject(0)) }
        val first = JSONArray().put(olderRelease)
        repeat(10) { first.put(stable("0.5.$it", 180 + it).put("assets", JSONArray())) }
        first.put(stable("0.6.0", 200).put("draft", true))
        first.put(release("0.6.0-rc1", 201, prerelease = true))
        while (first.length() < NextReleaseFeed.PAGE_SIZE) {
            first.put(JSONObject().put("tag_name", "windows-v0.5.${first.length()}"))
        }
        val second = JSONArray().put(stable("0.4.24", 146)).put(stable("0.4.23", 147))
        val requested = mutableListOf<Int>()
        val result = NextReleaseFeed.findLatest("0.4.21", 143) { number ->
            requested.add(number)
            if (number == 1) first else second
        }
        assertEquals(listOf(1, 2), requested)
        assertEquals("0.4.24", result.second?.version)
        assertEquals(146, result.second?.build)

        // Exercise the actual conditional scanner against the same out-of-order feed.
        // A cached first page must never hide a newer release found on a changed second page.
        val scanner = NextReleaseFeed.ConditionalScanner()
        val initial = scanner.latest("0.4.21", 143) { number, validator ->
            assertNull(validator)
            NextReleaseFeed.WirePage.Fresh(
                (if (number == 1) first else second).toString(), "\"page-$number\"",
            )
        }
        assertEquals(result.first, initial.first)
        assertEquals(result.second?.version, initial.second?.version)
        assertEquals(result.second?.build, initial.second?.build)
        assertEquals(result.second?.digest, initial.second?.digest)
        val visited = mutableListOf<Int>()
        val changed = scanner.latest("0.4.21", 143) { number, validator ->
            visited.add(number)
            assertEquals("\"page-$number\"", validator)
            if (number == 1) NextReleaseFeed.WirePage.Unchanged
            else NextReleaseFeed.WirePage.Fresh(
                JSONArray().put(stable("0.4.25", 148)).toString(), "\"changed\"",
            )
        }
        assertEquals(listOf(1, 2), visited)
        assertEquals("0.4.25", changed.second?.version)
        assertEquals(148, changed.second?.build)
        val failed = assertThrows(FeedFailure::class.java) {
            runBlocking {
                scanner.latest("0.4.21", 143) { number, _ ->
                    if (number == 1) NextReleaseFeed.WirePage.Unchanged
                    else throw FeedFailure("NETWORK")
                }
            }
        }
        assertEquals("NETWORK", failed.status)
    }

    @Test fun refusesToReportCurrentOrOfferAnUpdateFromATruncatedFeed() {
        var requests = 0
        val full = JSONArray().put(stable("0.4.22", 144))
        while (full.length() < NextReleaseFeed.PAGE_SIZE) full.put(JSONObject())

        val error = assertThrows(FeedFailure::class.java) {
            runBlocking {
                NextReleaseFeed.findLatest("0.4.21", 143) {
                    requests++
                    full
                }
            }
        }
        assertEquals("INVALID_FEED", error.status)
        assertEquals(NextReleaseFeed.MAX_PAGES, requests)
    }

    @Test fun conflictingSignedLookingAssetsAreNotAnUpdate() {
        assertThrows(FeedFailure::class.java) { NextReleaseFeed.read(page(asset(),asset()),tag,version) }
    }

    private fun stable(version: String, build: Int) = release(version, build, prerelease = false)

    private fun release(version: String, build: Int, prerelease: Boolean): JSONObject {
        val tag = "${NextRelease.PREFIX}$version"
        val name = "Weave-Next-$version-build$build-arm64-v8a.apk"
        val apk = asset(name).put("browser_download_url",
            "https://github.com/${NextRelease.REPO}/releases/download/$tag/$name")
        return page(apk).put("tag_name", tag).put("prerelease", prerelease)
    }
}
