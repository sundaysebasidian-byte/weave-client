package io.weave.client

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class DeviceLockPreferenceIntegrationTest {
    @Test fun storedTimeoutRejectsWrongTypeAndUnsupportedValues() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "qa_device_lock_boundary_" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            fun current() = readDeviceLockMinutes { prefs.getInt("minutes", -1) }
            assertEquals(-1, current())
            for (value in listOf(-1, 0, 1, 5, 15)) {
                assertTrue(prefs.edit().putInt("minutes", value).commit())
                assertEquals(value, current())
            }
            for (value in listOf(Int.MIN_VALUE, -2, 2, 16, Int.MAX_VALUE)) {
                assertTrue(prefs.edit().putInt("minutes", value).commit())
                assertEquals(0, current())
            }
            assertTrue(prefs.edit().putString("minutes", "-1").commit())
            assertEquals(0, current())
            assertTrue(prefs.edit().putBoolean("minutes", false).commit())
            assertEquals(0, current())
        } finally {
            assertTrue(context.deleteSharedPreferences(name))
        }
    }
}
