package io.weave.client.subscription

import android.app.job.JobInfo
import android.app.job.JobScheduler
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRetryConstraintTest {
    private val any=JobInfo.NETWORK_TYPE_ANY
    private val unmetered=JobInfo.NETWORK_TYPE_UNMETERED
    private val sixHours=21_600_000L

    @Test fun disablingWithOnlyOrphanRetryCancelsBothJobs() {
        var cancel=0
        assertTrue(sync(0,false,null,null,any,{cancel++},{error("separate retry cancel not needed")}){_,_->error("disabled")})
        assertEquals("disabled must remove the orphan retry",1,cancel)
    }
    @Test fun matchingUnmeteredRegularJobStillRetiresEarlierAnyRetry() {
        var retry=0
        assertTrue(sync(6,true,sixHours,unmetered,any,{error("do not cancel periodic")},{retry++}){_,_->error("regular already matches")})
        assertEquals("obsolete ANY retry must not survive tighter policy",1,retry)
    }
    @Test fun rejectedPeriodicRescheduleDoesNotRetainUnsafeRetry() {
        val actions=mutableListOf<String>()
        assertFalse(sync(6,true,sixHours,any,any,{error("do not cancel periodic")},{actions+="cancelRetry"}){_,network->
            assertEquals(unmetered,network);actions+="schedule";JobScheduler.RESULT_FAILURE
        })
        assertEquals(listOf("cancelRetry","schedule"),actions)
    }
    @Test fun compatibleOrStricterRetryAndMatchingRegularAreUntouched() {
        assertTrue(sync(6,true,sixHours,unmetered,unmetered,{error("cancel both")},{error("compatible retry")}){_,_->error("matching")})
        assertTrue(sync(6,false,sixHours,any,unmetered,{error("cancel both")},{error("stricter retry safe")}){_,_->error("matching")})
        assertTrue(sync(6,true,sixHours,unmetered,null,{error("cancel both")},{error("absent retry")}){_,_->error("matching")})
    }
    @Test fun disabledNoJobsAndChangingOrdinaryScheduleKeepExistingContracts() {
        assertTrue(sync(0,false,null,null,null,{error("no jobs")},{error("no retry")}){_,_->error("disabled")})
        var regularCalls=0
        assertTrue(sync(6,false,sixHours,unmetered,unmetered,{error("cancel both")},{error("safe retry")}){period,network->
            assertEquals(sixHours,period);assertEquals(any,network);regularCalls++;JobScheduler.RESULT_SUCCESS
        })
        assertEquals(1,regularCalls)
    }
    private fun sync(hours:Int, only:Boolean, pending:Long?, network:Int?, retryNetwork:Int?,
                     cancel:()->Unit, cancelRetry:()->Unit,schedule:(Long,Int)->Int):Boolean =
        synchronizeSubscriptionSchedule(hours,only,pending,network,cancel,pendingRetryNetworkType=retryNetwork,
            cancelRetry=cancelRetry,schedule=schedule)
}
