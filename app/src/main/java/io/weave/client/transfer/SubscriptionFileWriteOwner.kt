package io.weave.client.transfer

import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A selected provider may block while opening. Retire an acquired stream before writing
 * any payload if the owner was cancelled during that handoff. An already-started write
 * cannot be undone; we still close it and never publish a cancelled success. */
internal suspend fun writeSubscriptionFileOwned(bytes: ByteArray, open: () -> OutputStream?) {
    val owner = currentCoroutineContext()
    owner.ensureActive()
    val stream = try {
        open()
    } catch (failure: IOException) {
        owner.ensureActive()
        throw failure
    }
    if (stream == null) owner.ensureActive()
    try {
        requireNotNull(stream).use {
            owner.ensureActive()
            it.write(bytes)
            owner.ensureActive()
        }
    } catch (failure: IOException) {
        owner.ensureActive()
        throw failure
    }
    owner.ensureActive()
}
