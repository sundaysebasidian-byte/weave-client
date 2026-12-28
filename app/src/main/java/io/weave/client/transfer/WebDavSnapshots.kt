package io.weave.client.transfer

import android.util.Xml
import io.weave.client.subscription.SubscriptionUrlPolicy
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser

internal class DavFolder(address: String, user: String, password: String) {
    private val directory = SubscriptionUrlPolicy().validate(address).normalize().also {
        require(it.rawQuery == null && it.rawPath.endsWith('/') && it.toASCIIString().length <= 2048)
    }
    private val authorization = if (user.isBlank() && password.isEmpty()) null else {
        require(user.isNotBlank() && ':' !in user && password.isNotEmpty())
        Credentials.basic(user, password, Charsets.UTF_8)
    }

    fun request(filename: String? = null): Request.Builder {
        if (filename != null) require(VERSION.matches(filename))
        val destination = if (filename == null) directory else directory.resolve(filename)
        return Request.Builder().url(destination.toASCIIString()).apply {
            authorization?.let { header("Authorization", it) }
            header("Cache-Control", "no-store")
        }
    }

    fun filename(href: String): String? {
        val file = try { directory.resolve(href) } catch (_: IllegalArgumentException) { return null }
        val raw = file.rawPath?.substringAfterLast('/') ?: return null
        val name = if ('%' in raw) URI("x:/$raw").path.substring(1) else raw
        return name.takeIf { VERSION.matches(it) && DavSyncPolicy.isInside(directory, it, file) }
    }

    companion object {
        private val VERSION = Regex("weave-[0-9]{13}-[0-9a-f]{12}[.]weavebackup")
        fun nextVersion() = "weave-${System.currentTimeMillis()}-${UUID.randomUUID().toString().takeLast(12)}.${BackupCodec.FILE_EXTENSION}"
    }
}

internal enum class DavAction { LIST, UPLOAD, READ, CACHED }
internal class DavConflict : IOException()

/** Immutable encrypted snapshots for manual and explicitly scheduled exchange. */
internal class WebDavSnapshots(
    resolver: (String) -> Array<InetAddress>,
    base: OkHttpClient = OkHttpClient(),
) {
    private val policy = SubscriptionUrlPolicy()
    private val http = base.newBuilder()
        .proxy(Proxy.NO_PROXY)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(90, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = try {
                policy.validateResolvedAddresses(URI("https", null, hostname, -1, null, null, null), resolver).toList()
            } catch (error: Exception) {
                throw UnknownHostException("Invalid backup host").apply { initCause(error) }
            }
        })
        .build()

    suspend fun upload(folder: DavFolder, encrypted: ByteArray): String {
        require(encrypted.size in 1..BackupCodec.MAX_BACKUP_BYTES)
        val version = DavFolder.nextVersion()
        val request = folder.request(version).header("If-None-Match", "*")
            .put(encrypted.toRequestBody("application/octet-stream".toMediaType())).build()
        perform(request, 201, 0)
        return version
    }

    suspend fun download(folder: DavFolder, version: String) =
        perform(folder.request(version).get().build(), 200, BackupCodec.MAX_BACKUP_BYTES)

    suspend fun list(folder: DavFolder): List<String> {
        val body = """<D:propfind xmlns:D="DAV:"><D:prop><D:getlastmodified/></D:prop></D:propfind>"""
        val request = folder.request().header("Depth", "1")
            .method("PROPFIND", body.toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        val text = perform(request, 207, 512 * 1024).decodeToString(throwOnInvalidSequence = true)
        require("<!DOCTYPE" !in text && "<!ENTITY" !in text)
        val xml = Xml.newPullParser()
        xml.setInput(text.reader())
        val versions = sortedSetOf<String>()
        while (xml.next() != XmlPullParser.END_DOCUMENT) {
            require(xml.depth <= 32)
            if (xml.eventType == XmlPullParser.START_TAG && xml.namespace == "DAV:" && xml.name == "href") {
                folder.filename(xml.nextText().trim())?.let(versions::add)
            }
        }
        return versions.descendingSet().take(100)
    }

    private suspend fun perform(request: Request, success: Int, limit: Int): ByteArray =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (it.code == 412) throw DavConflict()
                            if (it.code != success) throw IOException("WebDAV HTTP ${it.code}")
                            if (limit == 0) return@use byteArrayOf()
                            if (it.body.contentLength() > limit) throw IOException("WebDAV size")
                            BackupFileReader.read(it.body.byteStream(), limit) { continuation.context.ensureActive() }
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }
}
