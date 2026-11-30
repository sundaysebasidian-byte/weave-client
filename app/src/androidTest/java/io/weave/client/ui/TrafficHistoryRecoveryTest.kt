package io.weave.client.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.diagnostics.*
import io.weave.client.ui.theme.WeaveTheme
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrafficHistoryRecoveryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun temporaryReadFailureCanRetryWithoutRotatingConsentOrLosingOlderRows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("traffic-ui-fixture-", ".tmp", context.cacheDir)
        val archive = TrafficArchive(file)
        val day = TrafficArchive.today()
        val token = checkNotNull(archive.configure(30, day).consent).token
        val key = TrafficKey(EvidenceAxis.ROUTE, EvidenceRoute.DIRECT.name)
        for (ago in 0L until 30) archive.append(token, day - ago, day, mapOf(key to TrafficCount(1, 2)))
        val fail = AtomicBoolean(true)
        try {
            compose.setContent { WeaveTheme {
                TrafficEvidenceScreen(archive, { if (fail.getAndSet(false)) throw IOException("retry fixture") }, {})
            } }
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithTag("traffic-history-retry").assertExists() }.isSuccess
            }
            compose.onNodeWithTag("traffic-history-retry").performClick()
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithTag("traffic-retention-30").assertIsSelected() }.isSuccess
            }
            compose.onNodeWithTag("traffic-history-list").performScrollToKey("filters")
            compose.onNodeWithTag("traffic-view-30").performClick()
            compose.onNodeWithTag("traffic-history-list").performScrollToKey(day - 29)
            compose.onNodeWithText(LocalDate.ofEpochDay(day - 29).toString()).assertExists()
            assertEquals(token, archive.read(day).consent?.token)
            assertEquals(30, archive.read(day).days.size)
        } finally { archive.configure(0, day) }
    }
}
