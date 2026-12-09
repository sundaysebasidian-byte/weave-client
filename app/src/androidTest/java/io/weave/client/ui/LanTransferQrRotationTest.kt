package io.weave.client.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertIsDisplayed
import io.weave.client.transfer.QrCodeGenerator
import io.weave.client.ui.theme.WeaveTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Rule
import org.junit.Test

class LanTransferQrRotationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun validReplacementHidesPreviousQrWhileNewCodeIsRendering() {
        val first = "weave://lan/synthetic-a"
        val next = "weave://lan/synthetic-b"
        val export = mutableStateOf(LanTransferState(exportLink = first, confirmationCode = "123456"))
        val nextStarted = AtomicBoolean(false)
        val holdReplacement = CountDownLatch(1)
        compose.setContent {
            WeaveTheme {
                LanTransferDialog(
                    state = export.value, subscriptions = emptyList(), onDismiss = {},
                    onStartExport = {}, onStopExport = {}, onImport = { _, _, _ -> }, onScanQr = {},
                    renderQr = { payload ->
                        if (payload == next) {
                            nextStarted.set(true)
                            check(holdReplacement.await(15, TimeUnit.SECONDS))
                        }
                        QrCodeGenerator.create(payload).asImageBitmap()
                    },
                )
            }
        }

        val list = compose.onNodeWithTag("lan-transfer-list", useUnmergedTree = true)
        val qr = compose.onNodeWithTag("lan-transfer-qr", useUnmergedTree = true)
        fun scrollToQrWhenReady() {
            compose.waitUntil(5_000) {
                runCatching {
                    list.performScrollToNode(hasTestTag("lan-transfer-qr"))
                    qr.performScrollTo().assertIsDisplayed()
                }.isSuccess
            }
        }
        try {
            scrollToQrWhenReady()
            compose.runOnIdle { export.value = export.value.copy(exportLink = next, confirmationCode = "654321") }
            compose.waitUntil(5_000) { nextStarted.get() }
            // The QR and code belong to the same lazy item. Prove that item is composed
            // while asserting the previous image is absent, not merely outside the viewport.
            list.performScrollToNode(hasTestTag("lan-transfer-code"))
            compose.onNodeWithTag("lan-transfer-code", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            qr.assertDoesNotExist()
            holdReplacement.countDown()
            scrollToQrWhenReady()
        } finally {
            holdReplacement.countDown()
        }
    }
}
