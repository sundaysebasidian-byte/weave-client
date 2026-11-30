package io.weave.client.core.ipc

import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class TaskerStatusProviderIntegrationTest {
    @Test fun onlyTheExactStatusPathCanBeGrantedAndUnpairedQueryIsDenied() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val uri = TaskerStatusAccess.uri(app)
        val info = checkNotNull(app.packageManager.resolveContentProvider(
            checkNotNull(uri.authority), PackageManager.GET_URI_PERMISSION_PATTERNS,
        ))
        assertFalse(info.exported)
        assertEquals(app.packageName + ":vpn", info.processName)
        val paths = checkNotNull(info.uriPermissionPatterns)
        assertEquals("/status", paths.single().path)
        assertFalse(paths.single().match("/status/other"))
        assertThrows(SecurityException::class.java) {
            app.contentResolver.query(uri, arrayOf(TaskerStatusAccess.COLUMN), null, null, null)?.close()
        }
    }
}
