package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionSourceDispatchTest {
    @Test fun explicitPendingSourceOpensOnlyOnceEvenAfterRemount() {
        var pending: ImportEntry? = ImportEntry.SCAN
        val opened = mutableListOf<ImportEntry>()
        fun consume(source: ImportEntry): Boolean {
            if (pending != source) return false
            pending = null
            return true
        }
        fun dispatch(request: ImportEntry?) = dispatchImportEntry(
            request, false, ::consume,
            { opened += it },
        )

        dispatch(pending)
        dispatch(ImportEntry.SCAN)
        dispatch(pending)
        assertNull(pending)
        assertEquals(listOf(ImportEntry.SCAN), opened)
    }

    @Test fun busyOrSupersededRequestCannotOpenAPicker() {
        var pending: ImportEntry? = ImportEntry.FILE
        val opened = mutableListOf<ImportEntry>()
        fun consume(source: ImportEntry): Boolean {
            if (pending != source) return false
            pending = null
            return true
        }
        fun dispatch(request: ImportEntry?, busy: Boolean) = dispatchImportEntry(
            request, busy, ::consume,
            { opened += it },
        )

        dispatch(ImportEntry.SCAN, false)
        assertEquals(ImportEntry.FILE, pending)
        dispatch(pending, true)
        dispatch(ImportEntry.FILE, false)
        assertNull(pending)
        assertEquals(emptyList<ImportEntry>(), opened)

        pending = ImportEntry.FILE
        dispatch(pending, false)
        assertNull(pending)
        assertEquals(listOf(ImportEntry.FILE), opened)
    }
}
