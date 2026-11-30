package io.weave.client.data

import org.junit.Assert.*
import org.junit.Test

class ExpertRoutingYamlTest {
    private val fixture = """
        proxies:
          - {name: 'fixture', type: socks5, server: localhost, port: 1, username: 'test', password: 'secret-a'}
        proxy-groups:
          - {name: 'choice', type: select, proxies: ['fixture', REJECT]}
        rules:
          - DOMAIN,one.test,choice
          - DOMAIN,two.test,fixture
          - MATCH,REJECT
    """.trimIndent()

    @Test fun compareMasksAuthNamesAndHostsAndSeparatesOrdering() {
        val reordered = fixture.replace("DOMAIN,one.test,choice\n  - DOMAIN,two.test,fixture", "DOMAIN,two.test,fixture\n  - DOMAIN,one.test,REJECT")
            .replace("secret-a", "secret-b")
        val result = ExpertRoutingYaml.compare(fixture, reordered)
        assertEquals(1, result.proxies.changed)
        assertEquals(ExpertRoutingYaml.Count(0, 0, 1, true), result.rules)
        assertEquals(listOf(6 to 7), result.ruleLines)
        assertFalse(listOf("secret", "choice", "one.test", "fixture").any { it in result.toString() })
    }

    @Test fun rejectsExecutableFieldsAliasesDuplicateKeysAndMultipleDocuments() {
        val drafts = listOf(
            "script: 'ignored'\n$fixture", "external-controller: '127.0.0.1:1'\n$fixture",
            "proxies: &x []\nproxy-groups: *x\nrules: [ 'MATCH,REJECT' ]",
            "rules: [ 'MATCH,REJECT' ]\nrules: [ 'MATCH,REJECT' ]", "$fixture\n---\n$fixture",
            "rules: [ !!binary 'aA==' ]", fixture.replace("port: 1", "port: 01")
        )
        for (draft in drafts) assertThrows(ExpertRoutingYaml.Issue::class.java) { ExpertRoutingYaml.validate(draft) }
    }

    @Test fun pinpointsUnknownTargetsAndInvalidFinalRule() {
        val unknown = assertThrows(ExpertRoutingYaml.Issue::class.java) {
            ExpertRoutingYaml.compare(fixture.replace("MATCH,REJECT", "MATCH,unknown"), fixture)
        }
        assertTrue(unknown.baseline)
        assertEquals(8, unknown.line)
        assertEquals(ExpertRoutingYaml.Reason.REFERENCE, unknown.reason)
        val order = assertThrows(ExpertRoutingYaml.Issue::class.java) {
            ExpertRoutingYaml.validate(fixture.replace("MATCH,REJECT", "DOMAIN,other.test,REJECT"))
        }
        assertEquals(ExpertRoutingYaml.Reason.RULE_ORDER, order.reason)
    }

    @Test fun boundsDocumentAndRuleCount() {
        assertThrows(ExpertRoutingYaml.Issue::class.java) { ExpertRoutingYaml.validate(" ".repeat(ExpertRoutingYaml.MAX_TEXT + 1)) }
        val oversizedRules = "rules:\n" + "  - DOMAIN,node.test,REJECT\n".repeat(128) + "  - MATCH,REJECT"
        assertThrows(ExpertRoutingYaml.Issue::class.java) { ExpertRoutingYaml.validate(oversizedRules) }
    }
}
