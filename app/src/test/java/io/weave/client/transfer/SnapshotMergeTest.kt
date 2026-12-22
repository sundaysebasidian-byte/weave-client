package io.weave.client.transfer

import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType
import org.junit.Assert.assertEquals
import org.junit.Test

class SnapshotMergeTest {
    private fun rule(id: Int, value: String, action: LocalRuleAction = LocalRuleAction.DIRECT) = LocalRouteRule(
        id = "00000000-0000-4000-8000-%012d".format(id), type = LocalRuleType.DOMAIN_SUFFIX, value = value, action = action,
    )

    @Test fun aRuleEditedAfterTheBackupMergesNextToItsOldVersion() {
        val local = listOf(rule(1, "new.example.com"), rule(2, "same.example.com"))
        val backup = listOf(rule(1, "old.example.com"), rule(2, "same.example.com", LocalRuleAction.REJECT))
        for (preferBackup in listOf(false, true)) {
            val merged = mergeLocalRules(local, backup, preferBackup)
            assertEquals(listOf("new.example.com", "same.example.com", "old.example.com"), merged.map { it.value })
            assertEquals(merged.size, merged.distinctBy { it.id }.size)
            assertEquals(local.map { it.id }, merged.take(2).map { it.id })
            assertEquals(if (preferBackup) LocalRuleAction.REJECT else LocalRuleAction.DIRECT, merged[1].action)
        }
    }

    @Test fun swappedValuesKeepTheirPlacesAndIds() {
        val local = listOf(rule(1, "a.example.com"), rule(2, "b.example.com"))
        val merged = mergeLocalRules(local, listOf(rule(1, "b.example.com"), rule(2, "a.example.com")), preferIncoming = true)
        assertEquals(local, merged)
    }
}
