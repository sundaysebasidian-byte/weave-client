package io.weave.client.core.control

import android.app.NotificationManager
import org.junit.Assert.*
import org.junit.Test

class AppAlertAcceptanceTest {
    private val none=NotificationManager.IMPORTANCE_NONE
    private val normal=NotificationManager.IMPORTANCE_DEFAULT
    @Test fun globallyDisabledDoesNotEvenCreateChannelOrNotify() {
        assertFalse(postAppControlAlert({false},{error("create")},{error("channel")},{error("notify")}))
    }
    @Test fun absentOrBlockedChannelNeverNotifies() {
        for(importance in listOf(null,none)) {
            val events=mutableListOf<String>()
            assertFalse(postAppControlAlert({events+="enabled";true},{events+="create"},{events+="channel";importance},{error("blocked")}))
            assertEquals(listOf("enabled","create","channel"),events)
        }
    }
    @Test fun securityExceptionsAtEveryPlatformStepAreExplicitRefusal() {
        for(failing in 0..3){
            var step=0
            fun next(){if(step++==failing)throw SecurityException("fixture")}
            assertFalse(postAppControlAlert({next();true},{next()},{next();normal},{next()}))
            assertEquals(failing+1,step)
        }
    }
    @Test fun acceptedManagerCallIsReportedOnlyAfterNotifyReturns() {
        val events=mutableListOf<String>()
        assertTrue(postAppControlAlert({events+="enabled";true},{events+="create"},{events+="channel";normal},{events+="notify"}))
        assertEquals(listOf("enabled","create","channel","notify"),events)
    }
    @Test fun unrelatedExceptionPropagatesRatherThanMarkingAcceptance() {
        val failure=IllegalStateException("fixture")
        val actual=assertThrows(IllegalStateException::class.java){postAppControlAlert({true},{},{normal},{throw failure})}
        assertSame(failure,actual)
    }
}
