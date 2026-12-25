package io.weave.client.ui

import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.domain.WeavePalette
import io.weave.client.transfer.AppearanceExchange
import io.weave.client.transfer.AppearanceIdentity
import io.weave.client.ui.theme.WeaveTheme
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AppearanceExchangeUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun receiverMustCompareFingerprintBeforeApplyingAndCanUndoAndForget() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val testPrefs = base.getSharedPreferences("test-appearance-receiver", Context.MODE_PRIVATE)
        check(testPrefs.edit().clear().commit())
        val isolated = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int) =
                if (name == "appearance-exchange-v1") testPrefs else super.getSharedPreferences(name, mode)
        }
        val open = mutableStateOf(true)
        val palette = mutableStateOf(WeavePalette.MINIMAL_PAPER)
        // A Compose semantics click does not guarantee focus for Android clipboard reads.
        val copied = mutableListOf<ClipData>()
        compose.setContent {
            WeaveTheme {
                CompositionLocalProvider(LocalContext provides isolated) {
                    if (open.value) AppearanceExchangeDialog(
                        palette.value,
                        { palette.value = it },
                        writeClipboard = { _, clip -> copied.add(clip) },
                    ) { open.value = false }
                }
            }
        }
        fun button(id: Int) = compose.onNodeWithText(base.getString(id))
        // The keyboard moves and covers these buttons as it opens and closes. This test is about the
        // exchange, so press them without depending on where they are at that moment.
        fun press(id: Int) = button(id).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        button(R.string.look_receive).performClick()
        button(R.string.look_copy_request).performClick()
        val request = compose.runOnIdle {
            val clip = copied.single()
            assertTrue(clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
            clip.getItemAt(0).text.toString()
        }
        val sender = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val reply = AppearanceExchange.reply(request, WeavePalette.MINIMAL_DARK, sender)
        compose.onNode(hasSetTextAction()).performTextReplacement(reply.text)
        press(R.string.look_check)
        compose.waitUntil(5000) { runCatching { button(R.string.look_trust_apply).fetchSemanticsNode() }.isSuccess }
        button(R.string.look_trust_apply).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement(AppearanceExchange.displayPin(reply.pin).substringAfterLast(' '))
        compose.runOnIdle { palette.value = WeavePalette.WATER_LILIES }
        button(R.string.look_conflict).assertExists()
        button(R.string.look_trust_apply).assertIsNotEnabled()
        compose.runOnIdle { assertFalse(testPrefs.contains("peer")); palette.value = WeavePalette.MINIMAL_PAPER }
        press(R.string.look_trust_apply)
        compose.waitUntil(5000) { palette.value == WeavePalette.MINIMAL_DARK }
        assertEquals(reply.pin, testPrefs.getString("peer", null))
        press(R.string.look_undo)
        compose.runOnIdle { assertEquals(WeavePalette.MINIMAL_PAPER, palette.value); open.value = false }
        compose.waitForIdle()
        compose.runOnIdle { open.value = true }
        press(R.string.look_revoke)
        compose.waitUntil(5000) { !testPrefs.contains("peer") }
    }

    @Test fun platformSignerSurvivesReloadWithoutExportingPrivateBytes() {
        val first = AppearanceIdentity.load()
        assertNull(first.private.encoded)
        assertArrayEquals(first.public.encoded, AppearanceIdentity.load().public.encoded)
        val request = AppearanceExchange.request()
        val response = AppearanceExchange.reply(request, WeavePalette.MINIMAL_PAPER, first)
        assertEquals(response.pin, AppearanceExchange.preview(request, response.text, null).pin)
    }
}
