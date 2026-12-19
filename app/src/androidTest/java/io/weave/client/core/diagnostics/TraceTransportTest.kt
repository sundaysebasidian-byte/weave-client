package io.weave.client.core.diagnostics

import android.os.Bundle
import android.os.Parcel
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.apps.InstalledAppRepository
import io.weave.client.core.ipc.CoreIpc
import org.junit.Assert.*
import org.junit.Test

class TraceTransportTest {
    @Test fun emptyPartialAndFullPagesKeepTheirOrderAndFieldsAcrossParcel() {
        for (size in listOf(0, 1, 12, AppConnectionTrace.CAPACITY)) {
            val rows = List(size) { index ->
                AppConnectionTrace.Entry(10000 + index, if (index % 2 == 0) 6 else 17,
                    65535 - index, 1754791234567L - index)
            }
            val parcel = Parcel.obtain()
            try {
                parcel.writeBundle(CoreIpc.encodeTrace(rows))
                parcel.setDataPosition(0)
                val data = requireNotNull(parcel.readBundle())
                assertEquals(setOf("uids", "protocols", "ports", "times"), data.keySet())
                assertEquals(rows, CoreIpc.decodeTrace(data))
            } finally {
                parcel.recycle()
            }
        }
    }

    @Test fun malformedColumnsNeverJoinUnrelatedPortsAndApps() {
        val rows = listOf(AppConnectionTrace.Entry(42, 6, 80, 1234))
        val bundle = CoreIpc.encodeTrace(rows)
        assertNull(CoreIpc.decodeTrace(Bundle()))
        assertNull(CoreIpc.decodeTrace(Bundle(bundle).apply { putIntArray("ports", intArrayOf(443, 53)) }))
        assertNull(CoreIpc.decodeTrace(Bundle(bundle).apply { remove("times") }))
        assertNull(CoreIpc.decodeTrace(Bundle(bundle).apply { putIntArray("uids", intArrayOf(-1)) }))
        assertNull(CoreIpc.decodeTrace(Bundle(bundle).apply { putIntArray("ports", intArrayOf(65536)) }))
    }

    @Test fun currentOwnerRequiresUniqueVisiblePackageAndCompatibleInstallationTime() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = InstalledAppRepository(context)
        val owner = requireNotNull(repo.connectionOwner(Process.myUid()))
        assertEquals(context.packageName, owner.app.packageName)
        assertTrue(owner.app.label.isNotBlank())
        assertEquals(owner.app, owner.appAt(System.currentTimeMillis()))
        assertNull(owner.appAt(owner.installedAt - 1))
        assertNull(repo.connectionOwner(-1))
        assertNull(repo.connectionOwner(Process.SYSTEM_UID))
    }
}
