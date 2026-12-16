package io.weave.client.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.R
import io.weave.client.core.diagnostics.AndroidLinkEvidence
import io.weave.client.core.dns.DnsProbeResult
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsTransport
import io.weave.client.core.diagnostics.EvidenceAxis
import io.weave.client.core.diagnostics.TrafficArchive
import io.weave.client.core.diagnostics.TrafficCount
import io.weave.client.core.diagnostics.TrafficKey
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class LocalEvidenceJourneyTest {
    // The journal suspends on IO. Queue its continuation on the Compose test clock.
    @get:Rule val compose = createComposeRule()

    @Test fun hostsPreviewIsDiscardedOnEditAndDismissal() {
        compose.setContent { PrivateHostsPreview(true) }
        val toggle = compose.onNodeWithTag("hosts-preview-toggle")
        val draft = compose.onNodeWithTag("hosts-preview-input")
        val result = compose.onNodeWithTag("hosts-preview-summary")
        toggle.performClick()
        draft.performTextReplacement("test.home.arpa 10.1.2.3")
        compose.onNodeWithTag("hosts-preview-check").performClick()
        result.assertExists()
        draft.performTextReplacement("unrelated.invalid")
        result.assertDoesNotExist()
        toggle.performClick();toggle.performClick()
        result.assertDoesNotExist()
    }

    @Test fun resolverHistorySavesOnlyAfterAnExplicitClickAndClears() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(app.cacheDir,"local-resolver-${UUID.randomUUID()}").apply { check(mkdir()) }
        val wrapped = object: ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = dir
        }
        val preset = DnsProfile.entries.first { it != DnsProfile.CUSTOM }
        val transport = DnsTransport.entries.first()
        val row = DnsProbeResult(preset,transport,"never-store.fixture.test",22,true,"private fixture")
        val state = DnsProbeState(results=mapOf(preset to row),completedAtMs=System.currentTimeMillis())
        val data = File(dir,"weave-resolver-runs-v1")
        try {
            compose.setContent {
                CompositionLocalProvider(LocalContext provides wrapped) { ResolverHistoryPanel(state) }
            }
            compose.onNodeWithTag("resolver-history-toggle").performClick()
            val empty = app.getString(R.string.local_evidence_empty)
            val saved = app.getString(R.string.local_dns_saved)
            val save = compose.onNodeWithTag("resolver-history-save")
            val clear = compose.onNodeWithTag("resolver-history-clear")
            fun awaitLabel(label: String) {
                compose.waitUntil(8_000) {
                    compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()
                }
            }

            awaitLabel(empty)
            assertFalse(data.exists())
            clear.assertIsNotEnabled()
            save.assertIsEnabled().performClick()

            // A file can appear before the UI has consumed the asynchronous result.
            awaitLabel(saved)
            save.assertIsNotEnabled()
            assertTrue(data.isFile)
            val encoded = data.readText()
            assertFalse(encoded.contains("fixture"))
            assertEquals(ResolverJournal.from(state), ResolverJournal.decode(encoded))
            clear.assertIsEnabled().performClick()

            // Do not tear down the fixture while the clearing coroutine is still returning.
            awaitLabel(empty)
            save.assertIsEnabled()
            clear.assertIsNotEnabled()
            assertFalse(data.exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun linkRefreshChangesOnlyLocalEvidence() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val reads = AtomicInteger(0)
        compose.setContent {
            AndroidLinkEvidenceRow(0L,null) {
                if (reads.incrementAndGet() == 1) AndroidLinkEvidence.NoDefault
                else AndroidLinkEvidence.Available(false,null,null,null,null)
            }
        }
        val noDefault = app.getString(R.string.local_link_no_default)
        compose.waitUntil(8_000) { compose.onAllNodes(androidx.compose.ui.test.hasText(noDefault)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(app.getString(R.string.local_link_refresh)).performClick()
        val notValidated = app.getString(R.string.local_link_not_validated)
        compose.waitUntil(8_000) { compose.onAllNodes(androidx.compose.ui.test.hasText(notValidated)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2,reads.get())
    }

    @Test fun androidLinkMarksObservedPortalAndKeepsUnavailablePrivateDnsUnknown() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            AndroidLinkEvidenceRow(1L, null) {
                AndroidLinkEvidence.Available(
                    validatedByAndroid = false, vpnTransport = false, ipv4Address = true,
                    ipv6Address = null, dnsServerCount = 1, captivePortal = true, privateDnsActive = null,
                )
            }
        }
        val seen = ctx.getString(R.string.diag_android_portal_present)
        compose.waitUntil(8_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText(seen)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(ctx.getString(R.string.diag_android_portal)).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.diag_android_private_dns)).assertExists()
        compose.onNode(
            androidx.compose.ui.test.hasText(ctx.getString(R.string.diag_android_unknown)) and
                androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("android-private-dns")),
        ).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.diag_android_inactive)).assertDoesNotExist()
    }

    @Test fun trafficConsentWideningAndReenableCannotRestoreOldRows() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.cacheDir,"local-traffic-${UUID.randomUUID()}").apply { check(mkdir()) }
        val file = File(dir,"evidence")
        try {
            val archive=TrafficArchive(file)
            val key=TrafficKey(EvidenceAxis.ROUTE,"DIRECT")
            val counts=mapOf(key to TrafficCount(1,2))
            val today=20_000L
            assertNull(archive.read(today).consent)
            archive.append(UUID.randomUUID(),today,today,counts)
            assertFalse(file.exists())
            val first=checkNotNull(archive.configure(1,today).consent)
            archive.append(first.token,today,today,counts)
            assertEquals(TrafficCount(1,2), archive.read(today).totals()[today])
            assertTrue(archive.configure(7,today+1).days.isEmpty())
            val second=checkNotNull(archive.configure(7,today+1).consent)
            archive.append(second.token,today+1,today+1,counts)
            archive.configure(0,today+1)
            assertFalse(file.exists())
            archive.configure(7,today+1)
            archive.append(second.token,today+1,today+1,counts)
            assertTrue(archive.read(today+1).days.isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
