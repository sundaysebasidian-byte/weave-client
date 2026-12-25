package io.weave.client.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import io.weave.client.ui.theme.WeaveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SubscriptionPickerUnavailableTest {
    @get:Rule val compose = createComposeRule()

    @Test fun mountedDraftPreservesMultilineInputButNeverReplaysErrorAfterEdit() {
        val remount = mutableStateOf(0)
        val draft = SubscriptionImportDraft().apply { open() }
        val state = mutableStateOf(SubscriptionImportState())
        val payload = "https://example.invalid/fixture\nss://synthetic#sample"
        compose.setContent {
            WeaveTheme {
                key(remount.value) {
                    ImportSubscriptionDialog(
                        state = state.value, draft = draft, onDismiss = {}, onImport = { _, _ -> },
                        onImportFile = { _, _ -> }, onImportQrImage = { _, _ -> }, onScanQr = { _, _ -> },
                        onClearError = { state.value = SubscriptionImportState() },
                    )
                }
            }
        }
        val name = compose.onNodeWithTag("subscription-import-name")
        val text = compose.onNodeWithTag("subscription-import-text")
        val textError = compose.onNodeWithTag("subscription-input-error", useUnmergedTree = true)
        name.performTextInput("fixture")
        text.performTextInput(payload)
        compose.runOnIdle {
            state.value = SubscriptionImportState(error = "Synthetic error")
            remount.value++
        }
        name.assertTextContains("fixture")
        text.assertTextContains(payload)
        textError.assertExists()
        text.performTextClearance()
        textError.assertDoesNotExist()
        compose.runOnIdle { draft.cameraDenied = true }
        compose.onNodeWithTag("subscription-action-error", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        textError.assertDoesNotExist()
    }

    @Test fun qrImagesUseTheImageOnlySystemPicker() {
        val selected = Uri.parse("content://example.com/test.png")
        var received: Uri? = null
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    check(contract is ActivityResultContracts.PickVisualMedia)
                    assertEquals(ActivityResultContracts.PickVisualMedia.ImageOnly, (input as PickVisualMediaRequest).mediaType)
                    dispatchResult(requestCode, selected)
                }
            }
        }
        compose.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
            WeaveTheme {
                ImportSubscriptionDialog(
                    state = SubscriptionImportState(), onDismiss = {}, onImport = { _, _ -> },
                    onImportFile = { _, _ -> error("Wrong picker") }, onImportQrImage = { _, uri -> received = uri },
                    onScanQr = { _, _ -> },
                )
            }
        } }
        compose.onNodeWithTag("subscription-add-IMAGE").performClick()
        compose.runOnIdle { assertEquals(selected, received) }
    }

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
            WeaveTheme {
                ImportSubscriptionDialog(
                    state = SubscriptionImportState(), onDismiss = {}, onImport = { _, _ -> },
                    onImportFile = { _, _ -> imports++ }, onImportQrImage = { _, _ -> imports++ },
                    onScanQr = { _, _ -> },
                )
            }
        } }
        val file = compose.onNodeWithTag("subscription-add-FILE")
        val image = compose.onNodeWithTag("subscription-add-IMAGE")
        val warning = compose.onNodeWithTag("subscription-file-picker-unavailable", useUnmergedTree = true)
        file.performClick()
        warning.assertIsDisplayed()
        image.performClick()
        warning.assertIsDisplayed()
        file.performClick()
        warning.assertDoesNotExist()
        assertEquals(3, attempts)
        assertEquals(0, imports)
    }
}
