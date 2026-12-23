package io.weave.client.core.engine

import io.weave.client.subscription.ClashYamlCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigOverrideTest {
    private val names = object : ConfigOverride.Names {
        override fun group(name: String) = "weave-group-1".takeIf { name == "Family" }
        override fun subscription(name: String) = "sub_a".takeIf { name == "Airport" }
        override val subscriptions = listOf("sub_a", "sub_b")
    }
    private val base = """
        mode: rule
        unified-delay: true
        dns:
          enable: true
          use-hosts: true
          fake-ip-filter:
            - "+.lan"
          nameserver:
            - "https://dns.example/dns-query"
          nameserver-policy:
            "+.corp.example":
              - "https://old.example/dns-query"
        proxies:
          - {name: "x", type: socks5, server: 127.0.0.1, port: 1}
        proxy-groups:
          - name: DEFAULT
            type: select
            proxies: ["x"]
        rules:
          - "MATCH,DEFAULT"
    """.trimIndent() + "\n"

    private val full = """
        # my own part
        unified-delay: false
        keep-alive-interval: 30
        mode: global
        tun: {enable: false}
        dns:
          prefer-h3: true
          use-hosts: false
          enable: false
          fake-ip-filter: ["+.console.example"]
          nameserver-policy:
            "+.corp.example": https://new.example/dns-query
            "+.team.example": [tls://dns.team.example]
        hosts:
          nas.example: 192.168.1.9
        proxies:
          - {name: Home, type: socks5, server: 127.0.0.1, port: 1080}
        proxy-groups:
          - {name: Fast, type: url-test, use: [Airport], filter: "(?i)tokyo", proxies: [Home]}
          - {name: Everything, type: select, include-all-providers: true, proxies: [Fast, DIRECT, Family]}
        rule-providers:
          mine: {type: inline, behavior: domain, payload: ["+.mine.example"]}
        rules:
          - RULE-SET,mine,Fast
          - DOMAIN-SUFFIX,direct.example,DIRECT
          - IP-CIDR,192.0.2.0/24,Everything,no-resolve
          - AND,((DOMAIN,a.example),(NETWORK,UDP)),REJECT
          - DOMAIN-REGEX,^a{1,3}\.example$,Family
          - MATCH,Fast
    """.trimIndent()

    private fun problem(text: String) = assertThrows(text, OverrideProblem::class.java) { ConfigOverride.parse(text) }.path

    @Test fun everySectionIsMergedAndTheRestIsNamed() {
        val plan = ConfigOverride.parse(full)
        assertEquals(listOf("mode", "tun", "dns.enable", "rules[5]"), plan.ignored)
        assertEquals(listOf("general" to 2, "dns" to 5, "hosts" to 1, "proxies" to 1, "proxy-groups" to 2, "rule-providers" to 1, "rules" to 5), plan.summary)
        assertEquals(setOf("Family"), plan.outerGroups)
        assertEquals(setOf("Airport"), plan.usedSubscriptions)
        assertTrue(plan.usesAllSubscriptions)
        assertEquals(listOf(
            "RULE-SET,own.mine,own.Fast", "DOMAIN-SUFFIX,direct.example,DIRECT", "IP-CIDR,192.0.2.0/24,own.Everything,no-resolve",
            "AND,((DOMAIN,a.example),(NETWORK,UDP)),REJECT", "DOMAIN-REGEX,^a{1,3}\\.example$,weave-group-1",
        ), plan.rules(names))

        val merged = ClashYamlCodec.read(plan.merge(base, names))
        assertEquals("rule", merged["mode"])
        assertEquals(false, merged["unified-delay"])
        assertEquals(30, merged["keep-alive-interval"])
        assertFalse("tun" in merged)
        assertEquals(mapOf("nas.example" to "192.168.1.9"), merged["hosts"])
        val dns = merged["dns"] as Map<*, *>
        assertEquals(true, dns["enable"])
        assertEquals(false, dns["use-hosts"])
        assertEquals(true, dns["prefer-h3"])
        assertEquals(setOf("+.lan", "+.console.example"), (dns["fake-ip-filter"] as List<*>).toSet())
        assertEquals(listOf("https://dns.example/dns-query"), dns["nameserver"])
        assertEquals(mapOf("+.corp.example" to listOf("https://new.example/dns-query"), "+.team.example" to listOf("tls://dns.team.example")), dns["nameserver-policy"])
        assertEquals(listOf("own.Home", "x"), (merged["proxies"] as List<*>).map { (it as Map<*, *>)["name"] })
        val groups = (merged["proxy-groups"] as List<*>).map { it as Map<*, *> }.associateBy { it["name"] }
        assertEquals(setOf("own.Fast", "own.Everything", "DEFAULT"), groups.keys)
        assertEquals(listOf("sub_a"), groups.getValue("own.Fast")["use"])
        assertEquals(listOf("own.Home"), groups.getValue("own.Fast")["proxies"])
        assertEquals(listOf("sub_a", "sub_b"), groups.getValue("own.Everything")["use"])
        assertEquals(listOf("own.Fast", "DIRECT", "weave-group-1"), groups.getValue("own.Everything")["proxies"])
        assertEquals(setOf("own.mine"), (merged["rule-providers"] as Map<*, *>).keys)
        assertEquals(listOf("MATCH,DEFAULT"), merged["rules"])
    }

    @Test fun nothingToAddLeavesTheConfigurationAsItWas() {
        assertEquals(base, ConfigOverride.parse("mode: global").merge(base, names))
    }

    @Test fun problemsNameTheSettingAndNotItsValue() {
        assertEquals("YAML", problem("a: [b"))
        assertEquals("unified-delay", problem("unified-delay: secret"))
        assertEquals("keep-alive-idle", problem("keep-alive-idle: 1"))
        assertEquals("dns.nameserver-policy.+.a.example", problem("dns: {nameserver-policy: {+.a.example: 192.0.2.1}}"))
        assertEquals("proxies: Broken", problem("proxies: [{name: Fine, type: direct}, {name: Broken, password: secret}]"))
        assertEquals("proxy-groups[0].type", problem("proxy-groups: [{name: A, type: relay, proxies: [DIRECT]}]"))
        assertEquals("rule-providers.a.type", problem("rule-providers: {a: {type: http, behavior: domain, url: 'https://a.example/'}}"))
        assertEquals("name: DIRECT", problem("proxy-groups: [{name: DIRECT, type: select, proxies: [REJECT]}]"))
        assertEquals("name: A", problem("proxy-groups: [{name: A, type: select, proxies: [DIRECT]}, {name: A, type: select, proxies: [DIRECT]}]"))
    }

    @Test fun rulesThatCannotWorkAreRefused() {
        for (line in listOf("PROCESS-NAME,com.example,DIRECT", "DOMAIN,a.example", "DOMAIN,a.example,b,DIRECT", "RULE-SET,missing,DIRECT",
            "AND,((PROCESS-NAME,x),(NETWORK,UDP)),DIRECT", "AND,((DOMAIN,a.example),DIRECT", "SUB-RULE,(NETWORK,TCP),x", "NONSENSE"))
            assertTrue(line, problem("rules:\n  - \"$line\"").startsWith("rules[0]"))
    }

    @Test fun aNameThatDoesNotExistStopsTheConfiguration() {
        fun fails(text: String) = assertThrows(OverrideProblem::class.java) { ConfigOverride.parse(text).run { rules(names); merge(base, names) } }
        fails("rules: ['DOMAIN,a.example,Nowhere']")
        fails("proxy-groups: [{name: A, type: select, use: [Gone]}]")
        fails("proxy-groups: [{name: A, type: select, proxies: [Gone]}]")
        fails("proxy-groups: [{name: A, type: select}]")
    }

    @Test fun textCannotLeaveItsQuotes() {
        val merged = ClashYamlCodec.read(ConfigOverride.parse("proxy-groups: [{name: \"a\\\"}, evil: {b\", type: select, proxies: [DIRECT]}]").merge(base, names))
        assertEquals("own.a\"}, evil: {b", ((merged["proxy-groups"] as List<*>).first() as Map<*, *>)["name"])
    }
}
