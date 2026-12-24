package io.weave.client.ui

import io.weave.client.core.hotspot.HotspotWifi
import org.junit.Assert.assertEquals
import org.junit.Test

class WifiJoinCodeTest {
    @Test fun reservedCharactersAreEscaped() {
        assertEquals("""WIFI:T:WPA;S:My\;Net\"1\";P:a\\b\:c\,d;;""", wifiJoinCode(HotspotWifi("My;Net\"1\"", "a\\b:c,d", 1, emptyList())))
    }

    @Test fun openHotspotHasNoPassword() {
        assertEquals("WIFI:T:nopass;S:Cafe;;", wifiJoinCode(HotspotWifi("Cafe", null, 0, emptyList())))
    }
}
