package io.weave.client.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.onNodeWithTag
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Rule
import org.junit.Test

class BackupPickerRecreationUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun returningFromThePickerWithoutTheVolatileKeyShowsRetryAndDoesNotRead() {
        var code = -1
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    code = requestCode
                }
            }
        }
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                WeaveTheme {
                    BackupScreen(BackupState(), onExport = { _, _ -> error("Unexpected export") },
                        onRead = { _, _ -> error("Read without an original key") },
                        onConfirmRestore = { error("Unexpected restore") }, onDismiss = {})
                }
            }
        }
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("synthetic fixture")
        compose.onNodeWithTag("backup-way-RESTORE").performClick()
        compose.onNodeWithText("读取备份").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            check(code >= 0)
            owner.activityResultRegistry.dispatchResult(code, Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://example.invalid/fixture")))
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(context.getString(R.string.backup_picker_interrupted)).assertExists()
    }
}
