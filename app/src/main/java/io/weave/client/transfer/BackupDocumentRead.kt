package io.weave.client.transfer

import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A selected document belongs to its caller until it can be handed to the decoder. */
internal suspend fun readBackupDocument(open: () -> InputStream?): ByteArray {
    val owner = currentCoroutineContext()
    owner.ensureActive()
    val input = try { open() } catch (unavailable: IOException) {
        owner.ensureActive()
        throw unavailable
    }
    if (input == null) {
        owner.ensureActive()
        error("无法读取所选文件")
    }
    return BackupFileReader.readOwned(input, BackupCodec.MAX_BACKUP_BYTES) { owner.ensureActive() }
}
