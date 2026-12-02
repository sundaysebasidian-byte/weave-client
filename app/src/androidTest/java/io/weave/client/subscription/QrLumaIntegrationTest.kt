package io.weave.client.subscription

import android.graphics.Bitmap
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.runBlocking
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class QrLumaIntegrationTest {
    @Test fun imageStripsMatchKotlinAndRespectOutputBoundaries() {
        val width = 1281
        val height = 783
        val count = width * 15
        val random = Random(721)
        val pixels = IntArray(width * 16) { random.nextInt() }
        val output = ByteArray(width * height) { 117 }
        val expected = output.copyOf()
        val offset = width * (height - 15)
        QrLuma.convert(pixels, output, offset, count, output.size.toLong())
        for (i in 0 until count) {
            val p = pixels[i]
            expected[offset + i] =
                (((p ushr 16 and 255) + 2 * (p ushr 8 and 255) + (p and 255)) / 4).toByte()
        }
        assertArrayEquals(expected, output)
    }

    @Test fun candidateCanRequireNativeInDeviceVerification() {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("requireRustQr") != "true") return
        System.loadLibrary("weave_qr_luma")
        val bridge = QrLuma::class.java.getDeclaredMethod(
            "convertNative", IntArray::class.java, ByteArray::class.java,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val output = ByteArray(3) { 117 }
        assertEquals(false, bridge.invoke(QrLuma, intArrayOf(0), output, Int.MAX_VALUE, 1))
        assertEquals(true, bridge.invoke(QrLuma, intArrayOf(-1), output, 1, 1))
        assertArrayEquals(byteArrayOf(117, -1, 117), output)
    }
    @Test fun importsLargePngAndComparesLuminancePathsOnArt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val width = 1536
        val height = 1024
        val count = width * height
        val text = "https://example.test/weave-qr-fixture"
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, width, height)
        val bitmap = Bitmap.createBitmap(IntArray(count) { i ->
            if (matrix[i % width, i / width]) 0xff000000.toInt() else -1
        }, width, height, Bitmap.Config.ARGB_8888)
        val png = java.io.File.createTempFile("weave-qr-", ".png", context.cacheDir)
        try {
            png.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertEquals(text, runBlocking { QrCodeImageReader(context).read(Uri.fromFile(png)) })

            if (InstrumentationRegistry.getArguments().getString("requireRustQr") != "true") return
            val strip = IntArray(width * 16)
            val luma = ByteArray(count)
            fun scan(native: Boolean): Long {
                val start = System.nanoTime()
                for (row in 0 until height step 16) {
                    bitmap.getPixels(strip, 0, width, 0, row, width, 16)
                    QrLuma.convert(strip, luma, row * width, strip.size, if (native) count.toLong() else 0)
                }
                assertEquals(text, QrImageTextDecoder.decode(
                    PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false),
                ))
                return System.nanoTime() - start
            }
            repeat(20) { scan(false); scan(true) }
            val kotlinTimes = LongArray(31)
            val rustTimes = LongArray(31)
            repeat(31) { i ->
                if (i % 2 == 0) {
                    kotlinTimes[i] = scan(false); rustTimes[i] = scan(true)
                } else {
                    rustTimes[i] = scan(true); kotlinTimes[i] = scan(false)
                }
            }
            kotlinTimes.sort()
            rustTimes.sort()
            instrumentation.sendStatus(0, android.os.Bundle().apply {
                putString("qrArt", "kotlin_p50_ns=${kotlinTimes[15]} native_p50_ns=${rustTimes[15]} " +
                    "kotlin_p95_ns=${kotlinTimes[29]} native_p95_ns=${rustTimes[29]}")
            })
        } finally {
            bitmap.recycle()
            png.delete()
        }
    }
}
