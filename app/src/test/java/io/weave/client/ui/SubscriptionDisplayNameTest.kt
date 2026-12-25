package io.weave.client.ui

import io.weave.client.domain.Subscription
import io.weave.client.domain.WeaveLanguage
import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionDisplayNameTest {
    @Test fun oldAndNewDefaultsSortByDisplayAndLeaveNamedSubscriptionsAlone() {
        val rows = listOf(Subscription("1", "", 1), Subscription("2", "未命名订阅", 1),
            Subscription("3", "Alpha", 1), Subscription("4", "自动", 1))
        assertEquals(listOf("Alpha", "Unnamed subscription", "Unnamed subscription", "自动"),
            rows.withDisplayNames("Unnamed subscription").map { it.name })
        assertEquals(listOf("1", "2", "3", "4"), rows.withDisplayNames("Abo").map { it.id })
        assertEquals("", rows.first().name)
        assertEquals("Imported “Unnamed subscription” safely",
            localizeWeaveText("已安全导入「未命名订阅」", WeaveLanguage.ENGLISH))
    }
}
