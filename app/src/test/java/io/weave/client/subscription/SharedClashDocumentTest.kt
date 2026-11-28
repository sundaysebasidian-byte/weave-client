package io.weave.client.subscription

import org.junit.Assert.assertEquals
import org.junit.Test

class SharedClashDocumentTest {
    @Test fun multilineConfigurationKeepsItsNodesInsteadOfImportingAnIncidentalLink() {
        val remote = "https://example.invalid/status"
        val document = """
            proxy-groups:
              - name: Fixture group
                type: url-test
                proxies: [Desk]
                url: >-
                  $remote
            proxies:
              - {name: Desk, type: http, server: example.invalid, port: 80}
        """.trimIndent()
        val withComments = "# Exported on Friday\n---\n" + document.replace("proxies:\n", "# Imported nodes\nproxies:\n")
        for (body in listOf(document, withComments)) {
            val shared = ExternalImportParser.fromSharedText(body)
            assertEquals(ExternalImport.Inline(body), shared)
            assertEquals("Desk", SubscriptionPayloadParser().parse((shared as ExternalImport.Inline).text).nodes.single().name)
        }
        assertEquals(remote, (ExternalImportParser.fromSharedText("Friday's subscription\n$remote") as ExternalImport.Remote).url)
        assertEquals(remote, (ExternalImportParser.fromSharedText("Friday list\n    $remote") as ExternalImport.Remote).url)
        assertEquals(remote, (ExternalImportParser.fromSharedText("Preview, proxies: 12 regions\n    $remote") as ExternalImport.Remote).url)
    }

    @Test fun plainTitlesBeginningWithASectionWordStillAllowAnIndentedLink() {
        val remote = "https://example.invalid/subscriptions/current"
        for (title in listOf("proxies: 12 regions", "proxy-providers: Nearby servers", "\"proxies\": \"Friday list\"")) {
            assertEquals(ExternalImport.Remote(remote, "example.invalid", null),
                ExternalImportParser.fromSharedText("$title\n    $remote")
            )
        }
    }

    @Test fun inlineCollectionsAndStandardYamlAnchorsStillIdentifyTheWholeDocument() {
        val remote = "https://example.invalid/status"
        val node = "{name: Desk, type: http, server: example.invalid, port: 80}"
        val appendedBlock = "status: >-\n  $remote"
        val documents = listOf(
            "proxies: [$node]\n$appendedBlock",
            "proxies: &nodes # Block list follows\n  - $node\n$appendedBlock",
            "saved-nodes: &nodes\n  - $node\nproxies: *nodes\n$appendedBlock",
        )
        for (document in documents) {
            assertEquals(ExternalImport.Inline(document), ExternalImportParser.fromSharedText(document))
            assertEquals("Desk", SubscriptionPayloadParser().parse(document).nodes.single().name)
        }
        val providers = "proxy-providers: {desk: {type: inline, payload: [$node]}}\n$appendedBlock"
        assertEquals(ExternalImport.Inline(providers), ExternalImportParser.fromSharedText(providers))
    }
}
