package io.weave.client.subscription

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.transfer.QrCodeGenerator
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test

class QrImageReaderIntegrationTest {
    @Test fun largePhotoAndOwnedBitmapDecodeTheSameUnicodePayload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val image = File.createTempFile("qr-fixture-", ".png", context.cacheDir)
        val expected = "fixture QR · 한글 · 中文 · 📱"
        val reader = QrCodeImageReader(context)
        val bitmap = QrCodeGenerator.create(expected, 1536)
        try {
            image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            assertEquals(expected, reader.read(Uri.fromFile(image)))
            assertEquals(expected, reader.readBitmap(bitmap))
            assertTrue(bitmap.isRecycled)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
            image.delete()
        }
    }

    @Test fun capturedProviderImageIsOpenedOnceAndUnknownOversizeIsRejected() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val reader = QrCodeImageReader(context)
        val expected = "single document snapshot · 中文"
        val image = QrCodeGenerator.create(expected, 640)
        val png = try {
            ByteArrayOutputStream().use { out ->
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            }
        } finally { image.recycle() }
        var opened = 0
        var closed = 0
        val decoded = reader.readCaptured {
            opened++
            check(opened == 1) { "provider changed after first open" }
            object : ByteArrayInputStream(png) {
                override fun close() { closed++; super.close() }
            }
        }
        assertEquals(expected, decoded)
        assertEquals(1, opened)
        assertEquals(1, closed)

        var produced = 0
        val cap = MAX_QR_IMAGE_BYTES
        val tooLarge = object : InputStream() {
            override fun read(): Int = if (produced >= cap + 1) -1 else { produced++; 0 }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (produced >= cap + 1) return -1
                val count = minOf(len, cap + 1 - produced)
                b.fill(0, off, off + count); produced += count
                return count
            }
            override fun close() { closed++ }
        }
        val rejected = runCatching { reader.readCaptured { tooLarge } }.exceptionOrNull()
        assertNotNull(rejected)
        assertTrue(rejected is QrImageTooLarge)
        assertEquals(cap + 1, produced)
        assertEquals(2, closed)
    }

}
