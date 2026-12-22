package io.weave.client.ui.update

import io.weave.client.lowerHex
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NextApkTransferTest {
    @Test
    fun slowLinksMayFinishTheArchiveButStalledOnesStillFail() {
        // The largest accepted APK over 1 Mbps, well beyond the limit for the redirect request.
        val slowest = NextRelease.MAX_BYTES * 8 / 1_000_000 * 1_000
        assertTrue(NextApkTransfer.archiveNetwork.callTimeoutMillis > slowest)
        assertEquals(30_000, NextApkTransfer.archiveNetwork.readTimeoutMillis)
        assertEquals(90_000, NextApkTransfer.network.callTimeoutMillis)
        assertFalse(NextApkTransfer.archiveNetwork.followRedirects)
    }

    private val rc5Asset =
        "/github-production-release-asset/1335945585/ecac8716-a65e-41d3-843f-e4caf7607afe"

    @Test
    fun observedGitHubCdnRouteIsLimitedToOurRepository() {
        assertTrue(NextApkTransfer.allowedAssetRedirect(
            ("https://release-assets.githubusercontent.com" + rc5Asset + "?token=sample").toHttpUrl()))
        assertFalse(NextApkTransfer.allowedAssetRedirect(
            ("https://release-assets.githubusercontent.com" + rc5Asset.replace("1335945585", "1335945586")).toHttpUrl()))
    }

    @Test
    fun rejectsNonHttpsLookalikesAlternatePortAndCredentials() {
        val badOrigins = listOf(
            "http://release-assets.githubusercontent.com",
            "https://release-assets.githubusercontent.com.other.example",
            "https://release-assets.githubusercontent.com:8443",
            "https://user@release-assets.githubusercontent.com",
            "https://objects.githubusercontent.com",
        )
        badOrigins.forEach { origin ->
            assertFalse(origin, NextApkTransfer.allowedAssetRedirect((origin + rc5Asset).toHttpUrl()))
        }
    }

    @Test
    fun copiedBytesReportProgressWhileDigestVerificationStillRejectsTampering() = runBlocking {
        val bytes = ByteArray(80_000) { it.toByte() }
        val tag = "weave-next-v0.4.23"
        val name = "Weave-Next-0.4.23-build145-arm64-v8a.apk"
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).lowerHex()
        val release = requireNotNull(NextRelease.parse(
            tag, false, false, "0.4.22", name, "sha256:$digest", bytes.size.toLong(),
            "https://github.com/${NextRelease.REPO}/releases/download/$tag/$name",
        ))
        val progress = mutableListOf<Int>()
        val output = ByteArrayOutputStream()
        NextApkTransfer.copyAndVerify(ByteArrayInputStream(bytes), output, release) { progress += it }
        assertArrayEquals(bytes, output.toByteArray())
        assertEquals(listOf(40, 81, 100), progress)

        bytes[0] = 1
        val rejected = runCatching {
            NextApkTransfer.copyAndVerify(ByteArrayInputStream(bytes), null, release) {}
        }
        assertTrue(rejected.exceptionOrNull() is NextApkFailure)
    }
}
