package io.weave.client.core.control

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenLogTest {
    private val log = ScreenLog(reportsStop = true)
    private fun ScreenLog.add(vararg events: Pair<Int, String>) = events.forEach { (type, screen) -> add(type, "app", screen) }

    @Test fun aPausedScreenIsVisibleUntilItStops() {
        log.add(ScreenLog.RESUMED to "a", ScreenLog.PAUSED to "a")
        assertEquals(setOf("app"), log.visible())
        log.add(ScreenLog.STOPPED to "a")
        assertEquals(emptySet<String>(), log.visible())
    }

    @Test fun movingBetweenScreensOfOneAppKeepsItVisible() {
        log.add(ScreenLog.RESUMED to "a", ScreenLog.PAUSED to "a", ScreenLog.RESUMED to "b", ScreenLog.STOPPED to "a")
        assertEquals(setOf("app"), log.visible())
        // A second copy of the same screen: the first one's stop must not close it.
        log.add(ScreenLog.PAUSED to "b", ScreenLog.RESUMED to "b", ScreenLog.STOPPED to "b")
        assertEquals(setOf("app"), log.visible())
        log.add(ScreenLog.PAUSED to "b", ScreenLog.STOPPED to "b")
        assertEquals(emptySet<String>(), log.visible())
    }

    @Test fun readingAStretchTwiceChangesNothing() {
        val events = arrayOf(ScreenLog.RESUMED to "a", ScreenLog.PAUSED to "a", ScreenLog.RESUMED to "b", ScreenLog.STOPPED to "a", ScreenLog.PAUSED to "b")
        for (from in events.indices) {
            val twice = ScreenLog(reportsStop = true)
            twice.add(*events)
            twice.add(*events.copyOfRange(from, events.size))
            assertEquals(setOf("app"), twice.visible())
            twice.add(ScreenLog.STOPPED to "b")
            assertEquals("from $from", emptySet<String>(), twice.visible())
        }
    }

    @Test fun aRestartClosesEverythingAndOldAndroidOnlyKnowsPauses() {
        log.add(ScreenLog.RESUMED to "a")
        log.add(ScreenLog.STARTUP, null, null)
        assertEquals(emptySet<String>(), log.visible())
        val old = ScreenLog(reportsStop = false)
        old.add(ScreenLog.RESUMED to "a", ScreenLog.PAUSED to "a", ScreenLog.RESUMED to "b")
        assertEquals(setOf("app"), old.visible())
        old.add(ScreenLog.PAUSED to "b")
        assertEquals(emptySet<String>(), old.visible())
    }
}
