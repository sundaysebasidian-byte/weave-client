package io.weave.client.subscription

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.weave.client.MainActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Query Android's resolver, not just the parser. Never opens the URL or launches an activity. */
class ExternalImportDispatchTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Suppress("DEPRECATION")
    private fun matches(intent: Intent): Boolean =
        context.packageManager.queryIntentActivities(intent.setPackage(context.packageName), PackageManager.MATCH_DEFAULT_ONLY)
            .any { it.activityInfo.name == MainActivity::class.java.name }

    @Test fun supportedWrapperSchemesReachTheImportActivity() {
        fun view(scheme: String) = Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://install-config?url=https%3A%2F%2Fexample.invalid%2Fprofile"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        ExternalImportParser.LINK_SCHEMES.forEach { scheme -> assertTrue(scheme, matches(view(scheme))) }
        assertFalse(matches(view("unsupported-fixture")))
    }

    @Test fun processTextAcceptsOnlyPlainSelections() {
        assertTrue(matches(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")))
        assertFalse(matches(Intent(Intent.ACTION_PROCESS_TEXT).setType("image/png")))
    }

    @Test fun yamlAttachmentAliasesReachTheShareReceiver() {
        for (mime in listOf("application/yaml", "application/x-yaml", "text/yaml", "text/x-yaml")) {
            assertTrue(mime, matches(Intent(Intent.ACTION_SEND).setType(mime)))
        }
        assertFalse(matches(Intent(Intent.ACTION_SEND).setType("image/png")))
    }
}
