package io.weave.client.transfer

import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A selected document belongs to its caller until it can be handed to the decoder. */
internal suspend fun readBackupDocument(open: () -> InputStream?): ByteArray {
    val owner = currentCoroutineContext()
    owner.ensureActive()
    val bytes = open()?.use { BackupFileReader.read(it, BackupCodec.MAX_BACKUP_BYTES) { owner.ensureActive() } }
        ?: error("无法读取所选文件")
    owner.ensureActive()
    return bytes
}
