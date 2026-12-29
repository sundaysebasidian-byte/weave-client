package io.weave.client.routing

import org.junit.Assert.*
import org.junit.Test

class RouteExpressionFixedWidthTest {
    @Test fun fixedWidthRegexRetainsExactAsciiGrammarAndFullStringMatching() {
        val expression = RouteExpression.parse("""re:^api[a-z0-9][a-z][0-9]\.test$""")!!
        assertEquals("""DOMAIN-REGEX,^api[a-z0-9][a-z][0-9]\.test$,REJECT""", expression.rule("REJECT"))
        for (host in listOf("api0z9.test", "apiaz0.test")) assertTrue(host, expression.matches(host, null, null))
        for (host in listOf("API0z9.test", "api0Z9.test", "api0z９.test", "api0z9.test\n", "api0z9.test.", "api0z99.test",
            "api0z9Xtest", "api0z9.tes", "api_z9.test", "api0z9.tes\u0000"))
            assertFalse(host, expression.matches(host, null, null))
        assertNull(RouteExpression.parse("""re:^api[0-9]\.test.*$"""))
        assertNull(RouteExpression.parse("""re:^\.test$"""))
        assertNull(RouteExpression.parse("""re:^api\.$"""))
        assertNotNull(RouteExpression.parse("re:^"+"a".repeat(63)+"""\.test$"""))
        assertNull(RouteExpression.parse("re:^"+"a".repeat(64)+"""\.test$"""))
    }
}
