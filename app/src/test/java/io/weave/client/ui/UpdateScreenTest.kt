package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateScreenTest {
    @Test fun everyControllerStateHasAnExplicitStrokeAndPrimaryAction() {
        fun screen(status: String, stroke: UpdateStroke, primary: UpdateAction?, hasRelease: Boolean = true, staged: Boolean = false) {
            val view = updateScreen(status, pickerError = false, ready = true)
            assertEquals(status, view.name)
            assertEquals(status, stroke, view.stroke)
            val actions = view.actions(hasRelease, staged)
            assertEquals(status, primary, actions.firstOrNull())
            assertEquals(status, actions.size, actions.distinctBy { it.tag }.size)
        }
        screen("CHECKING", UpdateStroke.CHECK, UpdateAction.CANCEL, hasRelease = false)
        screen("CURRENT", UpdateStroke.COMPLETE, UpdateAction.CHECK, hasRelease = false)
        screen("AVAILABLE", UpdateStroke.START, UpdateAction.DOWNLOAD)
        screen("DOWNLOADING", UpdateStroke.DOWNLOAD, UpdateAction.CANCEL)
        screen("VERIFIED", UpdateStroke.COMPLETE, UpdateAction.INSTALL, staged = true)
        screen("INSTALL_PERMISSION", UpdateStroke.COMPLETE, UpdateAction.INSTALL, staged = true)
        screen("INSTALLING", UpdateStroke.COMPLETE, null, staged = true)
        screen("INSTALL_FAILED", UpdateStroke.BROKEN, UpdateAction.INSTALL, staged = true)
        screen("VERIFY_FAILED", UpdateStroke.BROKEN, UpdateAction.RETRY)
        screen("SAVING", UpdateStroke.COMPLETE, null, staged = true)
        screen("SAVED", UpdateStroke.COMPLETE, UpdateAction.CLOSE)
        screen("SAVE_FAILED", UpdateStroke.BROKEN, UpdateAction.SAVE, staged = true)
        screen("RETRY_DOWNLOAD", UpdateStroke.BROKEN, UpdateAction.DOWNLOAD)
        screen("INELIGIBLE", UpdateStroke.BROKEN, UpdateAction.CLOSE, hasRelease = false)
        for (status in listOf("NETWORK", "LIMITED", "INVALID_FEED", "STORAGE", "NO_COMPATIBLE")) {
            screen(status, UpdateStroke.BROKEN, UpdateAction.RETRY, hasRelease = false)
        }
    }

    @Test fun pickerFailureAndRefreshFailureKeepOnlyTheApplicableRecoveryActions() {
        assertEquals(UpdateScreen.IDLE, updateScreen(null, false, true))
        assertEquals(UpdateScreen.PICKER_FAILED, updateScreen("VERIFIED", true, true))
        assertEquals(listOf(UpdateAction.SAVE, UpdateAction.INSTALL, UpdateAction.CHECK),
            UpdateScreen.PICKER_FAILED.actions(true, true))
        assertEquals(listOf(UpdateAction.RETRY, UpdateAction.INSTALL, UpdateAction.SAVE),
            UpdateScreen.NETWORK.actions(true, true))
        assertEquals(listOf(UpdateAction.RETRY), UpdateScreen.RETRY_DOWNLOAD.actions(false, false))
        for (staged in listOf(false, true)) {
            assertEquals(listOf(UpdateAction.RETRY, UpdateAction.SAVE), UpdateScreen.VERIFY_FAILED.actions(true, staged))
            assertEquals(UpdateScreen.VERIFY_FAILED, updateScreen("VERIFY_FAILED", true, true))
        }
    }

    @Test fun progressStartsAtTheOfferAndNeverLosesTheKnotOrOvershoots() {
        val line = OneStroke(260)
        assertEquals(0.25f, updateReveal(UpdateStroke.START, 1f), 0f)
        assertEquals(0.715f, updateReveal(UpdateStroke.DOWNLOAD, 0.62f), 0.0001f)
        assertEquals(1f, updateReveal(UpdateStroke.COMPLETE, 0f), 0f)
        for ((width, height) in listOf(312f to 150f, 272f to 150f, 592f to 88f)) {
            var previous = 0
            for (progress in -1..101) {
                val reveal = updateReveal(UpdateStroke.DOWNLOAD, progress / 100f)
                val count = line.updateShape(width, height, reveal, broken = false, rtl = false)
                assertTrue(count in maxOf(previous, 65)..260)
                if (progress == 0) assertEquals(65, count)
                previous = count
            }
            assertEquals(line.count, previous)
            assertTrue(line.y.min() > 0f)
            assertTrue(line.x.take(line.count / 2).max() > width / 2)
            if (width == 312f) assertEquals(33.2f, line.y.min(), 0.1f)
        }
    }

    @Test fun failedTipDropsOnlyAtTheBreakAndMirrorsWithDirection() {
        val line = OneStroke(260)
        val reveal = updateReveal(UpdateStroke.BROKEN, 1f)
        val count = line.updateShape(312f, 150f, reveal, broken = true, rtl = false)
        assertEquals(125, count)
        assertEquals(74f, line.y[88], 0.001f)
        assertEquals(96f, line.y[count - 1], 0.001f)
        val end = line.x[count - 1]
        line.updateShape(312f, 150f, reveal, broken = true, rtl = true)
        assertEquals(312f - end, line.x[count - 1], 0.001f)
        assertEquals(96f, line.y[count - 1], 0.001f)
    }
}
