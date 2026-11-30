package io.weave.client.routing

import org.junit.Assert.*
import org.junit.Test

class RouteExpressionTest {
    private fun row(value: String) = LocalRouteRule(type = LocalRuleType.EXPRESSION, value = value, action = LocalRuleAction.REJECT)
    @Test fun precedenceAndFirstRealMatch() {
        val regular = row("""re:^api[0-9]\.test$ & tcp & port:442-444""").copy(action = LocalRuleAction.DIRECT)
        val combination = row("(*.example.test | +.dev.test) & !(tcp & port:443) & (tcp | udp)")
        val plain = row("named.test | tcp & port:443")
        val service = LocalRouteRule(type = LocalRuleType.DOMAIN_SERVICE, value = "+.example.test:442-444/tcp+udp", action = LocalRuleAction.DEFAULT)
        val rows = listOf(regular, combination, service, plain)
        for (host in listOf("a.example.test","x.a.example.test","example.test","dev.test","b.dev.test","notdev.test","api3.test","api33.test","named.test",""))
            for (net in listOf("tcp", "udp", null)) for (port in listOf(441,442,443,444,445,null)) {
                val expected = when {
                    host == "api3.test" && net == "tcp" && port != null && port in 442..444 -> regular
                    (host.endsWith(".example.test") || host == "dev.test" || host.endsWith(".dev.test")) && !(net == "tcp" && port == 443) && net != null -> combination
                    (host == "example.test" || host.endsWith(".example.test")) && net != null && port != null && port in 442..444 -> service
                    host == "named.test" || net == "tcp" && port == 443 -> plain
                    else -> null
                }
                assertEquals("$host/$net:$port", expected, LocalRuleMatcher.firstMatch(host, null, rows, net, port))
            }
    }

    @Test fun rejectsUnboundedOrInvalidInput() {
        val bad = listOf("*.test", "x.test && tcp", "tcp |", "(tcp", "port:0", "port:65536", "port:30-12",
            "udp,tcp", "tcp| |udp", "!".repeat(7)+"tcp", List(14) { "tcp" }.joinToString("|"),
            "x".repeat(254), """re:^(a+)+\.test$""", """re:^.*\.test$""", """re:^x\1\.test$""",
            """re:^x[[:digit:]]\.test$""", """re:^api[0-9]\.test""", "tcp\nudp")
        for (text in bad) assertTrue(text, runCatching { LocalRuleCompiler.compile(listOf(row(text))) }.isFailure)
        val allowed = LocalRuleCompiler.compile(listOf(row("api.test | tcp & !udp"))).single()
        assertEquals("OR,((DOMAIN,api.test),(AND,((NETWORK,TCP),(NOT,((NETWORK,UDP)))))),REJECT", allowed)
    }
}
