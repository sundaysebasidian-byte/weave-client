package io.weave.client.transfer

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class WebDavSnapshotsTest {
    private val folder = DavFolder("https://example.org/backups/", "test", "fixture-only")

    @Test fun versionLinksCannotPointOutsideTheConfiguredDirectory() {
        val name = DavFolder.nextVersion()
        assertEquals(name, folder.filename("/backups/$name"))
        assertEquals(name, folder.filename("https://example.org/backups/$name"))
        for (href in listOf("https://other.example/backups/$name", "/$name", "$name?token=x", "../$name", "$name#fragment")) {
            assertNull(folder.filename(href))
            assertThrows(IllegalArgumentException::class.java) { folder.request(href) }
        }
        for (url in listOf("http://example.org/", "https://127.0.0.1/", "https://user@example.org/",
            "https://example.org/?pwd=secret", "https://example.org/backups")) {
            assertTrue(runCatching { DavFolder(url, "", "") }.isFailure)
        }
        assertFalse(folder.toString().contains("fixture-only"))
    }

    @Test fun encodedVersionSegmentIsDecodedOnceAndStillInsideFolder() {
        val name = "weave-1700000000000-abcdef123456.weavebackup"
        assertEquals(name,folder.filename(name.replaceFirst("w","%77")))
        assertEquals(name,folder.filename(name.replace(".","%2E")))
        assertNull(folder.filename("%2577"+name.drop(1)))
        assertNull(folder.filename("%2F"+name))
        assertNull(folder.filename("../"+name))
        assertNull(folder.filename(name+"?x=1"))
    }

    @Test fun directoriesWithEncodedNamesStillListTheirVersions() {
        val name = DavFolder.nextVersion()
        for ((typed, listed) in listOf("备份" to "%E5%A4%87%E4%BB%BD", "a@b.com" to "a%40b.com", "it's" to "it%27s", "%e5%a4%87" to "%E5%A4%87")) {
            val folder = DavFolder("https://example.org/dav/$typed/", "", "")
            assertEquals(typed, name, folder.filename("/dav/$listed/$name"))
            assertEquals(typed, name, folder.filename("https://EXAMPLE.org:443/dav/$listed/$name"))
            assertNull(typed, folder.filename("/dav/other/$name"))
            assertNull(typed, folder.filename("https://example.org:8443/dav/$listed/$name"))
        }
        // An encoded separator is part of a name, not another directory level.
        assertNull(DavFolder("https://example.org/a/b/", "", "").filename("/a%2Fb/$name"))
    }

    @Test fun conditionalCreationAndBoundedReadNeverFollowRedirectsOrRetryAConflict() = runBlocking {
        val payload = byteArrayOf(5, 8, 13)
        var calls = 0
        var code = 201
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val request = chain.request()
            assertTrue(request.url.toString().startsWith("https://example.org/backups/weave-"))
            assertNotNull(request.header("Authorization"))
            if (request.method == "PUT") assertEquals("*", request.header("If-None-Match"))
            Response.Builder().code(code).message("fixture").request(request)
                .header("Location", "https://other.example/").protocol(Protocol.HTTP_1_1)
                .body(payload.toResponseBody()).build()
        }.build()
        val dav = WebDavSnapshots({ error("Offline fixture") }, client)
        val file = dav.upload(folder, payload)
        code = 200
        assertArrayEquals(payload, dav.download(folder, file))
        code = 412
        assertTrue(runCatching { dav.upload(folder, payload) }.exceptionOrNull() is DavConflict)
        code = 302
        assertTrue(runCatching { dav.download(folder, file) }.exceptionOrNull() is IOException)
        assertEquals(4, calls)
    }
}
