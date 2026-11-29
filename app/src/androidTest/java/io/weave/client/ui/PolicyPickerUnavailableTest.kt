package io.weave.client.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PolicyPickerUnavailableTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unavailableDocumentProviderShowsMessageAndAllowsACanceledRetry() {
        var attempts = 0
        var imports = 0
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    when (++attempts) {
                        1 -> throw ActivityNotFoundException("synthetic missing picker")
                        2 -> throw SecurityException("synthetic managed picker")
                        else -> dispatchResult<Uri?>(requestCode, null)
                    }
                }
            }
        }
        compose.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
            WeaveTheme { PolicyPackDialog(PolicyPackState(), { imports++ }, { _, _ -> }, {}, {}) }
        } }
        val button = compose.onNodeWithText("导入 .weave-policy JSON")
        val warning = compose.onNodeWithText("无法打开系统文件选择器。请安装或启用文件管理应用后重试。")
        repeat(2) {
            button.performClick()
            warning.assertIsDisplayed()
        }
        button.performClick()
        warning.assertDoesNotExist()
        assertEquals(3, attempts)
        assertEquals(0, imports)
    }
}
