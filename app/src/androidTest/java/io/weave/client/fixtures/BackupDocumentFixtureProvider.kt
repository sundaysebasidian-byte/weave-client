package io.weave.client.fixtures

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One memory-only synthetic document for a separately installed, same-signed acceptance app. */
class BackupDocumentFixtureProvider : ContentProvider() {
    companion object {
        const val ACCEPTANCE = "io.weave.client.next.acceptance"
        const val AUTHORITY = "$ACCEPTANCE.test.backup-fixture"
        val document: Uri = Uri.parse("content://$AUTHORITY/synthetic")
    }

    private class Fixture(val bytes: ByteArray, holdOpen: Boolean) {
        val permitsOpen = CountDownLatch(if (holdOpen) 1 else 0)
        val opened = AtomicInteger()
        val read = AtomicInteger()
        val closed = AtomicInteger()
    }

    @Volatile private var fixture: Fixture? = null
    private val callbacks by lazy {
        Handler(HandlerThread("synthetic-backup-fd").apply { start() }.looper)
    }

    override fun onCreate() = true

    private fun authorized() {
        val app = checkNotNull(context)
        if (app.packageName != "$ACCEPTANCE.test" || callingPackage != ACCEPTANCE ||
            app.packageManager.checkSignatures(Binder.getCallingUid(), Process.myUid()) != PackageManager.SIGNATURE_MATCH
        ) throw SecurityException("Acceptance fixture only")
    }

    @Synchronized
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        authorized()
        return when (method) {
            "prepare" -> {
                check(fixture == null)
                val values = requireNotNull(extras)
                val bytes = requireNotNull(values.getByteArray("bytes"))
                require(bytes.size in 1..256 * 1024)
                fixture = Fixture(bytes, values.getBoolean("holdOpen"))
                Bundle.EMPTY
            }
            "release" -> {
                checkNotNull(fixture).permitsOpen.countDown()
                Bundle.EMPTY
            }
            "status" -> {
                val entry = checkNotNull(fixture)
                Bundle().apply {
                    putInt("opened", entry.opened.get())
                    putInt("read", entry.read.get())
                    putInt("closed", entry.closed.get())
                }
            }
            "retire" -> {
                fixture?.permitsOpen?.countDown()
                fixture = null
                Bundle.EMPTY
            }
            else -> throw UnsupportedOperationException()
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        authorized()
        if (uri != document || mode != "r") throw FileNotFoundException("Unsupported fixture document")
        val entry = fixture ?: throw FileNotFoundException("No test document prepared")
        if (entry.opened.incrementAndGet() != 1) throw FileNotFoundException("Fixture may only be opened once")
        if (!entry.permitsOpen.await(20, TimeUnit.SECONDS)) throw FileNotFoundException("Fixture gate timed out")

        val storage = checkNotNull(context?.getSystemService(StorageManager::class.java))
        return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = entry.bytes.size.toLong()

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                entry.read.incrementAndGet()
                if (offset >= entry.bytes.size) return 0
                val start = offset.toInt()
                val count = minOf(size, entry.bytes.size - start)
                entry.bytes.copyInto(data, startIndex = start, endIndex = start + count)
                return count
            }

            override fun onRelease() { entry.closed.incrementAndGet() }
        }, callbacks)
    }

    override fun getType(uri: Uri): String? {
        authorized()
        return if (uri == document) "application/octet-stream" else null
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = throw UnsupportedOperationException()
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
