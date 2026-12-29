package io.weave.client.subscription

import io.weave.client.transfer.BackupFileReader
import java.io.InputStream

internal const val MAX_QR_IMAGE_BYTES = 20 * 1024 * 1024

internal class QrImageTooLarge : SubscriptionImportException("二维码图片不能超过 20 MiB")

/** Own one provider stream. Subsequent metadata and pixel decoding use only the captured bytes. */
internal fun readQrImageEnvelope(open: () -> InputStream?, checkActive: () -> Unit): ByteArray {
    checkActive()
    val stream = open() ?: throw SubscriptionImportException("无法读取所选二维码图片")
    return BackupFileReader.readOwned(stream, MAX_QR_IMAGE_BYTES, checkActive, ::QrImageTooLarge)
}
