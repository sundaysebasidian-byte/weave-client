package io.weave.client.core.diagnostics

import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Uses platform value objects only. No device network, location or resolver is queried. */
@RunWith(AndroidJUnit4::class)
class AndroidLinkObservationTest {
    @Test fun portalObservationAndMissingPropertiesAreKeptSeparate() {
        val caps = NetworkCapabilities()
        val snapshot = checkNotNull(describeAndroidLink(caps, null))
        assertEquals(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL), snapshot.captivePortal)
        assertNull(snapshot.privateDnsActive)
        assertNull(snapshot.dnsServerCount)
        var network = 0
        val changed = readDefaultLinkSnapshot(active = { ++network }, read = { snapshot })
        assertSame(AndroidLinkEvidence.Unavailable, changed)
    }

    @Test fun missingAndUnsupportedPrivateDnsAreNotReportedAsOff() {
        assertNull(describeAndroidLink(null, null))
        val properties = LinkProperties()
        val older = checkNotNull(describeAndroidLink(null, properties, Build.VERSION_CODES.O_MR1))
        assertNull(older.privateDnsActive)
        assertNull(older.captivePortal)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val newer = checkNotNull(describeAndroidLink(null, properties))
            assertEquals(properties.isPrivateDnsActive, newer.privateDnsActive)
        }
    }
}
