package io.weave.client.routing

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class RuleClockBootRegressionTest {
    private val known=RuleClock(1_800_000_000_000L,1234,12)
    private val unknown=known.copy(boot=-1)
    @Test fun timedCreationRequiresKnownBootButPermanentAlwaysWorks(){
        for(minutes in listOf(15,60,RuleClock.END_OF_DAY)){
            assertFalse(unknown.canCreateDeadline(minutes))
            assertThrows(IllegalArgumentException::class.java){unknown.deadline(minutes)}
            assertTrue(known.canCreateDeadline(minutes))
            assertTrue(known.deadline(minutes)>known.wall)
        }
        for(clock in listOf(known,unknown)){
            assertTrue(clock.canCreateDeadline(0));assertEquals(0L,clock.deadline(0))
            assertFalse(clock.canCreateDeadline(-7));assertThrows(IllegalArgumentException::class.java){clock.deadline(-7)}
        }
    }
    @Test fun twoUnknownBootsCannotExtendACurrentTemporaryRule(){
        val timed=AppDomainRule("fixture.app","example.org",DestinationAction.DIRECT,until=known.deadline(60),created=unknown)
        assertEquals(0L,timed.remaining(unknown))
        assertEquals(0L,timed.remaining(unknown.copy(wall=unknown.wall+100,elapsed=unknown.elapsed+100)))
        assertEquals(0L,timed.remaining(known))
        val current=timed.copy(created=known)
        assertEquals(3_600_000L,current.remaining(known))
        assertEquals(0L,current.remaining(unknown))
        assertEquals(0L,current.remaining(known.copy(boot=13)))
        assertEquals(3_599_900L,current.remaining(known.copy(wall=known.wall+100,elapsed=known.elapsed+100)))
    }
    @Test fun legacyWallCapPermanentAndKnownDstSemanticsRemain(){
        val permanent=AppDomainRule("fixture.app","example.org",DestinationAction.REJECT)
        assertEquals(Long.MAX_VALUE,permanent.remaining(unknown))
        val legacy=permanent.copy(until=known.wall+30*3_600_000)
        assertEquals(MAX_RULE_DURATION,legacy.remaining(unknown))
        assertEquals(0L,legacy.remaining(unknown.copy(wall=legacy.until)))
        val zone=ZoneId.of("America/Los_Angeles")
        val wall=ZonedDateTime.parse("2026-11-01T00:00:00-07:00[America/Los_Angeles]").toInstant().toEpochMilli()
        val start=RuleClock(wall,100,12)
        assertEquals(25*3_600_000L,start.deadline(RuleClock.END_OF_DAY,zone)-wall)
        val row=permanent.copy(until=start.deadline(15),created=start)
        assertEquals(900_000L,row.remaining(start))
        assertEquals(0L,row.remaining(start.copy(wall=wall-1)))
        assertEquals(0L,row.remaining(start.copy(elapsed=900_100L)))
        assertEquals(0L,row.remaining(start.copy(wall=wall+900_000)))
    }
}
