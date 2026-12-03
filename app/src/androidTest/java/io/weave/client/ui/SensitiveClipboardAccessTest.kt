package io.weave.client.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SensitiveClipboardAccessTest {
    private fun clipboardContext(service: () -> Any?) =
        object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.CLIPBOARD_SERVICE) service() else super.getSystemService(name)
        }

    @Test fun unavailableClipboardDoesNotCrashOrReportSuccess() {
        assertFalse(copySensitiveText(clipboardContext { null }, "fixture", "synthetic"))
    }

    @Test fun policyDeniedClipboardDoesNotCrashOrReportSuccess() {
        assertFalse(copySensitiveText(clipboardContext { throw SecurityException("managed profile") }, "fixture", "synthetic"))
    }
}
