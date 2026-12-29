package io.weave.client.core.control

import org.junit.Assert.*
import org.junit.Test

class NodeAlertDeliveryTest {
    private val now=1_800_000_000_000L
    private fun failure(name:String,at:Long=now)=NodeFailure(name,5,3,at-60_000,at,0)
    private fun decide(policy:NodeAlertPolicy, rows:List<NodeFailure>, at:Long,
                       recover:(Set<String>)->Unit = {}, deliver:(NodeFailure)->Boolean):NodeAlertPolicy.Decision =
        policy.decide(rows,at,recover,deliver)

    @Test fun refusedNotificationDoesNotConsumeSameNodeOrGlobalCooldown() {
        val policy=NodeAlertPolicy()
        val attempts=mutableListOf<String>()
        decide(policy,listOf(failure("a")),now){attempts+=it.name;false}
        val accepted=decide(policy,listOf(failure("a",now+1)),now+1){attempts+=it.name;true}
        assertEquals(listOf("a","a"),attempts)
        assertEquals("a",accepted.alert?.name)
        assertNull(decide(policy,listOf(failure("a",now+2)),now+2){error("accepted notification must throttle")}.alert)
    }
    @Test fun refusalNeverMarksPhantomShownRecovery() {
        val policy=NodeAlertPolicy()
        decide(policy,listOf(failure("a")),now){false}
        val recovered=decide(policy,emptyList(),now+1){error("empty rows")}.recovered
        assertTrue("no notification was accepted, so none should be recovered",recovered.isEmpty())
    }
    @Test fun refusalDoesNotPreventDifferentNodeOnNextEligibleTick() {
        val policy=NodeAlertPolicy()
        decide(policy,listOf(failure("a")),now){false}
        assertEquals("b",decide(policy,listOf(failure("b",now+1)),now+1){true}.alert?.name)
    }
    @Test fun throwingDeliveryDoesNotCommitStateAndLaterAcceptedDeliveryDoes() {
        val policy=NodeAlertPolicy()
        assertThrows(IllegalStateException::class.java){decide(policy,listOf(failure("a")),now){error("fixture platform refusal")}}
        assertEquals("a",decide(policy,listOf(failure("a",now+1)),now+1){true}.alert?.name)
        assertEquals(setOf("a"),decide(policy,emptyList(),now+2){error("no candidate")}.recovered)
    }
    @Test fun existingRecoveryCallbackRunsBeforeAcceptedNewAlertAndThresholdsRemain() {
        val policy=NodeAlertPolicy()
        decide(policy,listOf(failure("a")),now){true}
        val events=mutableListOf<String>()
        val later=now+NodeAlertPolicy.BETWEEN_MS
        val decision=decide(policy,listOf(failure("b",later)),later,
            recover={it.forEach{n->events+="recover:$n"}}){events+="post:${it.name}";true}
        assertEquals(listOf("recover:a","post:b"),events)
        assertEquals(setOf("a"),decision.recovered);assertEquals("b",decision.alert?.name)
        assertNull(decide(policy,listOf(failure("c",later+1)),later+1){error("global throttle")}.alert)
        val time=later+NodeAlertPolicy.BETWEEN_MS
        assertNull(decide(policy,listOf(failure("c",time),failure("DIRECT",time)),time){error("network down must not blame nodes")}.alert)
    }
}
