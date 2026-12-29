package io.weave.client.subscription

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.InputStream
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class QrCodeImageReader(context: Context) {
    private val appContext = context.applicationContext

    /** Decodes a camera preview entirely on-device and releases its native pixel buffer. */
    suspend fun readBitmap(bitmap: Bitmap): String = readBitmap(bitmap, allowNative = false)

    private suspend fun readBitmap(bitmap: Bitmap, allowNative: Boolean): String {
        try {
            return withContext(Dispatchers.Default) {
                decodeAndRecycle(bitmap, allowNative)
            }
        } finally {
            // Also cover cancellation before the Default dispatcher starts the decode block.
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    suspend fun read(uri: Uri): String = withContext(Dispatchers.IO) {
        val declaredLength = qrImageReadStage {
            appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull()
        if (declaredLength != null && declaredLength > MAX_QR_IMAGE_BYTES) {
            throw SubscriptionImportException("二维码图片不能超过 20 MiB")
        }

        readCaptured { appContext.contentResolver.openInputStream(uri) }
    }

    /** Bounds and pixels must come from the same bounded provider snapshot. */
    internal suspend fun readCaptured(open: () -> InputStream?): String = withContext(Dispatchers.IO) {
        val owner = currentCoroutineContext()
        val encoded = qrImageReadStage {
            readQrImageEnvelope(open) { owner.ensureActive() }
        }.getOrElse { error ->
            if (error is QrImageTooLarge) throw error
            throw SubscriptionImportException("无法读取所选二维码图片")
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        qrImageReadStage {
            BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        }.getOrElse {
            throw SubscriptionImportException("无法读取所选二维码图片")
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw SubscriptionImportException("无法读取所选二维码图片")
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            // QR decoding only needs luminance; RGB_565 halves the native bitmap allocation.
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bitmap = qrImageReadStage(disposeOnCancellation = { decoded: Bitmap? ->
            if (decoded != null && !decoded.isRecycled) decoded.recycle()
        }) {
            BitmapFactory.decodeByteArray(encoded, 0, encoded.size, options)
        }.getOrNull() ?: throw SubscriptionImportException("无法读取所选二维码图片")

        // A decoder may round up the last sampled pixel. Reject larger unexpected output
        // before allocating the luminance plane, without changing the existing sample size.
        if (bitmap.width > MAX_DECODE_DIMENSION + 1 || bitmap.height > MAX_DECODE_DIMENSION + 1) {
            bitmap.recycle()
            throw SubscriptionImportException("无法读取所选二维码图片")
        }
        readBitmap(bitmap, allowNative = true)
    }

    private suspend fun decodeAndRecycle(bitmap: Bitmap, allowNative: Boolean): String {
        return try {
            decode(bitmap, allowNative)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: NotFoundException) {
            throw SubscriptionImportException("图片中没有识别到二维码")
        } catch (error: SubscriptionImportException) {
            throw error
        } catch (_: Exception) {
            throw SubscriptionImportException("二维码图片识别失败")
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private suspend fun decode(bitmap: Bitmap, allowNative: Boolean): String {
        val width = bitmap.width
        val height = bitmap.height
        val decodeScope = currentCoroutineContext()
        val luminance = ByteArray(Math.multiplyExact(width, height))
        val rowsPerRead = minOf(height, 16)
        val pixels = IntArray(width * rowsPerRead)
        for (firstRow in 0 until height step rowsPerRead) {
            decodeScope.ensureActive()
            val rows = minOf(rowsPerRead, height - firstRow)
            bitmap.getPixels(pixels, 0, width, 0, firstRow, width, rows)
            val offset = firstRow * width
            QrLuma.convert(pixels, luminance, offset, width * rows, if (allowNative) width.toLong() * height else 0L)
        }
        val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
        return QrImageTextDecoder.decode(source)
    }

    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width / sample > MAX_DECODE_DIMENSION || height / sample > MAX_DECODE_DIMENSION) {
            sample *= 2
        }
        return sample
    }

    private companion object {
        // A 1536px edge is ample for phone screenshots and keeps ZXing's temporary pixel array
        // bounded when a user selects a very large camera image.
        const val MAX_DECODE_DIMENSION = 1536
    }
}

/** A synchronous document-provider read can return after its UI owner was cancelled. */
internal suspend fun <T> qrImageReadStage(disposeOnCancellation: (T) -> Unit = {}, read: () -> T): Result<T> {
    val owner = currentCoroutineContext()
    owner.ensureActive()
    val result = runCatching(read)
    try {
        owner.ensureActive()
    } catch (cancelled: CancellationException) {
        // A successful last-stage decode may have allocated a bitmap before cancellation arrived.
        result.getOrNull()?.let(disposeOnCancellation)
        throw cancelled
    }
    val failure = result.exceptionOrNull()
    if (failure is CancellationException) throw failure
    return result
}
