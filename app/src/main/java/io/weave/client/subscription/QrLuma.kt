package io.weave.client.subscription

internal object QrLuma {
    private val available by lazy {
        try {
            System.loadLibrary("weave_qr_luma")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun convert(pixels: IntArray, luma: ByteArray, offset: Int, count: Int, totalPixels: Long) {
        if (totalPixels >= 1_000_000L && available && nativeOrFallback(pixels, luma, offset, count)) return
        for (index in 0 until count) {
            val argb = pixels[index]
            val red = argb ushr 16 and 0xff
            val green = argb ushr 8 and 0xff
            val blue = argb and 0xff
            luma[offset + index] = ((red + 2 * green + blue) / 4).toByte()
        }
    }

    private fun nativeOrFallback(pixels: IntArray, luma: ByteArray, offset: Int, count: Int): Boolean =
        try {
            convertNative(pixels, luma, offset, count)
        } catch (_: UnsatisfiedLinkError) {
            false
        }

    private external fun convertNative(pixels: IntArray, luma: ByteArray, offset: Int, count: Int): Boolean
}
