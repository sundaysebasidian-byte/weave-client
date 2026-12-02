package io.weave.client.subscription
import com.google.zxing.*
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.random.Random

fun main(args: Array<String>) {
    val nativeExpected = args.single() == "native"
    val bridge = QrLuma::class.java.getDeclaredMethod("convertNative", IntArray::class.java, ByteArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    bridge.isAccessible = true
    if (nativeExpected) {
        System.loadLibrary("weave_qr_luma")
        check(bridge.invoke(QrLuma, intArrayOf(0x11ccbbaa), ByteArray(1), 0, 1) == true)
        for ((o,n) in listOf(-1 to 1, 1 to 1, 0 to 2, Int.MAX_VALUE to 1, 0 to -1, 0 to 0)) {
            check(bridge.invoke(QrLuma, intArrayOf(0), ByteArray(1), o, n) == false)
        }
    }
    val x=1281; val y=783
    val expected = "fixture QR · 한글 · 中文 · 📱"
    val bits = QRCodeWriter().encode(expected, BarcodeFormat.QR_CODE, x, y, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
    val rng=Random(721)
    for (mode in listOf("normal","inverted","random","blank")) {
        val luma=ByteArray(x*y)
        val pixels=IntArray(16*x)
        for (row in 0 until y step 16) {
            val count=minOf(16,y-row)*x
            for (i in 0 until count) pixels[i] = when(mode) {
                "normal" -> if(bits[i%x,row+i/x]) 0 else -1
                "inverted" -> if(bits[i%x,row+i/x]) -1 else 0
                "random" -> rng.nextInt()
                else -> -1
            }
            QrLuma.convert(pixels,luma,row*x,count,(x*y).toLong())
            for(i in 0 until count) {
                val p=pixels[i]
                check(luma[row*x+i]==(((p ushr 16 and 255)+2*(p ushr 8 and 255)+(p and 255))/4).toByte())
            }
        }
        val source = PlanarYUVLuminanceSource(luma,x,y,0,0,x,y,false)
        val decoded = try { QrImageTextDecoder.decode(source) } catch(_: NotFoundException) { null }
        check(decoded == if(mode=="normal"||mode=="inverted") expected else null)
    }
    println("Kotlin/JNI/ZXing parity (${args.single()}): normal, inverted, random, blank; all strips exact")
}
