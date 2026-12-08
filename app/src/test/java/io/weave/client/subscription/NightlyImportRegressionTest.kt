package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test

class NightlyImportRegressionTest {
    @Test fun exportedClipboardAndQrRecognizeUtf8SignatureWithoutChangingTheAddress() {
        val url = "https://desk.invalid/profile?tag=%2B"
        val signed = "  \uFEFF  $url#Home"
        val qr = QrSubscriptionDecoder()
        assertEquals(url, (ExternalImportParser.fromSharedText(signed) as ExternalImport.Remote).url)
        assertTrue(qr.isRemoteLink(signed))
        assertEquals(QrSubscriptionInput.RemoteUrl(url), qr.decode(signed))
        assertEquals(ExternalImport.Inline("a\uFEFFb"), ExternalImportParser.fromSharedText("a\uFEFFb"))
    }

    @Test fun emptyWrapperNameDoesNotHideTheOuterBookmarkTitle() {
        for (name in listOf("", "%20", "%09")) {
            val share = ExternalImportParser.fromLink("clash://install-config?url=https%3A%2F%2Fdesk.invalid%2Fprofile&name=$name#Home+Work") as ExternalImport.Remote
            assertEquals("Home+Work", share.suggestedName)
        }
    }

    @Test fun renewedShortPlanWarnsAfterOfflineGapOnceAndRetriesIfPostingFailed() {
        val missed = "OK:SOON:1000"
        val fresh = SubscriptionAlert.evaluate(10,100,4000,2000)
        assertEquals(missed, fresh.deliver(missed, 2000) { false })
        val saved = fresh.deliver(missed, 2000) { assertEquals("OK:SOON:4000", it.key); true }
        assertEquals("OK:SOON:4000", saved)
        assertEquals(saved, fresh.deliver(saved, 2000) { error("Repeated alert") })
        assertEquals(saved, fresh.deliver(missed, 999) { error("Minor extension before expiry") })
    }

    @Test fun allImportSessionsDropExpiredPayloadsButStaleClicksKeepFreshOnes() {
        var clock = 0L
        val parsed = ParsedSubscription(SubscriptionFormat.URI_LIST, 1, setOf("http"), listOf(ParsedNode("Local","http")))
        val p = PreparedSubscription("fixture", parsed, SubscriptionImportCounts(1,0,0,1), parsed.format)
        val preview = MigrationPreviewSession { clock }
        val token = preview.prepare("demo","local://fixture",p).token
        val batch = MigrationBatchSession { clock }
        val batchToken = batch.prepare(listOf(PreparedSourceMigration("demo","local://fixture",p))).token
        val catalog = ClientSourceSession { clock }
        val catalogueToken = catalog.prepare("demo", listOf(ClientSourceRecord(ClientSourceEntry("1","demo"),"local://fixture") { "demo" })).token
        clock = 300_000_000_000L
        fun rejected() {
            assertThrows(IllegalArgumentException::class.java) { preview.consume(token) }
            assertThrows(IllegalArgumentException::class.java) { batch.consume(batchToken) }
            assertThrows(IllegalArgumentException::class.java) { catalog.select(catalogueToken,setOf("1")) }
        }
        rejected()
        clock = 0L
        rejected() // An expired holder has discarded even its token and retained payload.
    }

    @Test fun unrelatedCmfaFoldersDoNotHideValidProfilesOrTouchTheirContents() {
        val uuid = "/e90e17e1-8711-4de1-9983-c37b874eaa78"
        val dir = "vnd.android.document/directory"
        val calls = mutableListOf<String>()
        val profiles = CmfaProfileCatalogue.records("/", CmfaDocument("/","All",dir), { id ->
            calls += id
            when (id) {
                "/" -> listOf(CmfaDocument("/Archive","Archive",dir), CmfaDocument(uuid,"Mine",dir))
                uuid -> listOf(CmfaDocument("$uuid/config.yaml","config.yaml","text/plain"))
                else -> error("Unexpected read")
            }
        }) { error("Unused") }
        assertEquals(listOf("/",uuid),calls)
        assertEquals(listOf("Mine"), profiles.map { it.entry.name })
    }

    @Test fun cancellingProfileDiscoveryDoesNotKeepQueryingTheDocumentProvider() {
        val uuid = "/e90e17e1-8711-4de1-9983-c37b874eaa78"
        val dir = "vnd.android.document/directory"
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            CmfaProfileCatalogue.records(uuid, CmfaDocument(uuid,"Mine",dir),
                { throw java.util.concurrent.CancellationException() }, { error("Unused") })
        }
    }

    @Test fun twoLocalReferencesReadOneConsistentFileAndRetainBothCollections() {
        val input = """proxy-providers:
  primary: {type: file, path: ./providers/work.yaml}
  secondary: {type: file, path: providers/work.yaml}
"""
        var reads = 0
        val result = CmfaProviderSnapshot.materialize(input) {
            reads++
            "proxies: [{name: Fixture$reads, type: http, server: example.invalid, port: 80}]"
        }
        val providers = ClashYamlCodec.read(result)["proxy-providers"] as Map<*,*>
        val names = providers.values.map {
            (((it as Map<*,*>)["payload"] as List<*>).single() as Map<*,*>)["name"]
        }
        assertEquals(listOf("Fixture1", "Fixture1"),names)
        assertEquals(1, reads)
    }
}
