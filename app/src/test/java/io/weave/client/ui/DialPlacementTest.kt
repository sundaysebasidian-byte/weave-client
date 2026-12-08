package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialPlacementTest {
    @Test fun regularWindowsRetainTheOriginalPosition() {
        assertEquals(DialPlacement(95, 318, 300, 176), placeModeDial(411,891,520,300,176,16,26,false))
        assertEquals(DialPlacement(16, 318, 300, 176), placeModeDial(411,891,520,300,176,16,26,true))
    }
    @Test fun compactOrPrelayoutWindowNeverPushesOptionsOffScreen() {
        for (w in listOf(0,1,8,30,320,411)) for(h in listOf(0,1,8,30,93,188,300,891))
            for(anchor in listOf(-999,0,17,530)) for(rtl in listOf(false,true)) {
                val a = placeModeDial(w,h,anchor,300,176,16,26,rtl)
                assertTrue(a.x >= 0 && a.y >= 0 && a.x + a.width <= w && a.y + a.height <= h)
                if (w > 0 && h > 0) assertTrue(a.width > 0 && a.height > 0)
            }
    }
}
