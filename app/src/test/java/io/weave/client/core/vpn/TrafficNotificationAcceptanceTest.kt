package io.weave.client.core.vpn

import io.weave.client.core.engine.EngineRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import org.junit.Assert.*
import org.junit.Test

class TrafficNotificationAcceptanceTest {
    @Test fun deniedPostDoesNotConsumeIdenticalContent() {
        val policy=TrafficNotificationPolicy()
        var attempts=0
        assertFalse(policy.publishIfChanged("revised") { attempts++; throw SecurityException("fixture") })
        assertTrue(policy.publishIfChanged("revised") { attempts++ })
        assertFalse(policy.publishIfChanged("revised") { attempts++ })
        assertEquals(2,attempts)
    }

    @Test fun missingBlockedAndDeniedChannelCannotDriveNotificationOnlySampling() {
        var inspected=0
        val absent=TrafficNotificationPolicy.notificationVisible({true},{inspected++;null},0)
        assertFalse(absent);assertEquals(1,inspected)
        assertFalse(TrafficNotificationPolicy.notificationVisible({true},{0},0))
        assertTrue(TrafficNotificationPolicy.notificationVisible({true},{3},0))
        assertFalse(TrafficNotificationPolicy.notificationVisible({false},{error("disabled")},0))
        assertFalse(TrafficNotificationPolicy.notificationVisible({throw SecurityException("fixture")},{error("denied")},0))
        assertFalse(TrafficNotificationPolicy.notificationVisible({true},{throw SecurityException("fixture")},0))
        assertEquals(TrafficSurface.WIDGET,TrafficNotificationPolicy.surface(true,true,absent){true})
        assertEquals(TrafficSurface.NONE,TrafficNotificationPolicy.surface(true,true,absent){false})
    }

    @Test fun widgetKeepsSamplingAfterDeniedNotificationAndSameTextReappears() {
        val policy=TrafficNotificationPolicy()
        var surface=TrafficSurface.NOTIFICATION
        var denied=true
        var attempts=0
        var posts=0
        val result=EngineRuntimeSnapshot("node","",null,0,0,0)
        fun sample():Long?=policy.sample({surface},{result}) {_,_->
            policy.publishIfChanged("identical") { attempts++; if(denied)throw SecurityException("fixture");posts++ }
        }
        try {
            VpnRuntimeState.update(ConnectionState.CONNECTING)
            VpnRuntimeState.update(ConnectionState.CONNECTED)
            assertNotNull(sample())
            assertEquals(1,attempts);assertEquals(0,posts)
            surface=TrafficSurface.WIDGET;assertNotNull(sample());assertEquals("node",VpnRuntimeState.exitName.value)
            denied=false;surface=TrafficSurface.NOTIFICATION
            assertNotNull(sample());assertEquals(2,attempts);assertEquals(1,posts)
            assertNotNull(sample());assertEquals(2,attempts)
            surface=TrafficSurface.WIDGET;assertNotNull(sample())
            surface=TrafficSurface.NOTIFICATION;assertNotNull(sample())
            assertEquals(3,attempts);assertEquals(2,posts)
        } finally {VpnRuntimeState.update(ConnectionState.DISCONNECTED)}
    }

    @Test fun observedHiddenFirstSurfaceRearmsIdenticalTextBeforeQueryCompletes() {
        val policy=TrafficNotificationPolicy()
        var posts=0
        var queries=0
        var surface=TrafficSurface.WIDGET
        val runtime=EngineRuntimeSnapshot("node","",null,0,0,0)
        fun publish() { policy.publishIfChanged("same") { posts++ } }
        try {
            VpnRuntimeState.update(ConnectionState.CONNECTING)
            VpnRuntimeState.update(ConnectionState.CONNECTED)
            publish()
            policy.sample({surface},{queries++;surface=TrafficSurface.NOTIFICATION;runtime}) {_,_->publish()}
            assertEquals(2,posts)
            assertEquals(1,queries)
            surface=TrafficSurface.NONE
            assertNull(policy.sample({surface},{queries++;runtime}){_,_->publish()})
            assertEquals(1,queries)
            surface=TrafficSurface.NOTIFICATION
            policy.sample({surface},{queries++;runtime}){_,_->publish()}
            assertEquals(3,posts)
            assertEquals(2,queries)
        } finally {VpnRuntimeState.update(ConnectionState.DISCONNECTED)}
    }

    @Test fun visibleConsumerRetiredDuringNullQueryStopsSamplingImmediately() {
        val policy=TrafficNotificationPolicy()
        var surface=TrafficSurface.WIDGET
        try {
            VpnRuntimeState.update(ConnectionState.CONNECTING)
            VpnRuntimeState.update(ConnectionState.CONNECTED)
            assertNull(policy.sample({surface},{surface=TrafficSurface.NONE;null}){_,_->error("notified")})
        } finally {VpnRuntimeState.update(ConnectionState.DISCONNECTED)}
    }

    @Test fun unrelatedPostErrorStillPropagatesWithoutMarkingAcceptance() {
        val policy=TrafficNotificationPolicy();val error=IllegalStateException("fixture")
        assertSame(error,assertThrows(IllegalStateException::class.java){policy.publishIfChanged("same"){throw error}})
        assertTrue(policy.publishIfChanged("same") {})
    }
}
