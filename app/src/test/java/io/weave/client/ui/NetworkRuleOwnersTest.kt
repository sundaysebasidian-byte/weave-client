package io.weave.client.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkRuleOwnersTest {
    private val installed = mapOf("app.own" to listOf("app.own"), "app.shared" to listOf("app.shared", "app.other"), "app.odd" to emptyList())

    private fun identified(vararg apps: String, blocked: Set<String> = emptySet()) =
        ruleOwnersIdentified(apps.toList(), blocked, installed::get)

    @Test fun aRuleLeftBehindByAnUninstalledAppDoesNotBlockTheOthers() {
        assertTrue(identified("app.gone"))
        assertTrue(identified("app.own", "app.gone", "app.own"))
        assertTrue(identified("app.gone", blocked = setOf("app.gone")))
    }

    @Test fun sharedUnknownAndBlockedOwnersAreStillRefused() {
        for (app in listOf("app.shared", "app.odd")) assertFalse(app, identified("app.own", app))
        assertFalse(identified("app.own", blocked = setOf("app.own")))
    }
}
