package io.weave.client.ui

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import kotlin.math.abs

/** EMULATOR ONLY: applies a real viewport and font scale, then restores the display it found. */
class EmulatorDisplayRule(private val widthDp: Int, private val fontScale: Float) : TestRule {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    override fun apply(base: Statement, description: Description) = object : Statement() {
        override fun evaluate() {
            assertTrue("Refuse display changes on a real phone", Build.HARDWARE == "ranchu" && Build.MODEL.startsWith("sdk_gphone"))
            val size = Regex("Override size: (\\d+x\\d+)").find(shell("wm size"))?.groupValues?.get(1)
            val density = Regex("Override density: (\\d+)").find(shell("wm density"))?.groupValues?.get(1)
            val font = shell("settings get system font_scale").toFloatOrNull()
            try {
                // wm size takes pixels; at 160 dpi one pixel is one dp.
                shell("wm density 160")
                shell("wm size ${widthDp}x1080")
                shell("settings put system font_scale $fontScale")
                val deadline = System.currentTimeMillis() + 10_000
                while (System.currentTimeMillis() < deadline && !applied()) Thread.sleep(50)
                val config = instrumentation.targetContext.resources.configuration
                assertEquals("Actual Android viewport", widthDp, config.screenWidthDp)
                assertEquals("Actual Android font scale", fontScale, config.fontScale, 0.01f)
                base.evaluate()
            } finally {
                shell(if (font == null) "settings delete system font_scale" else "settings put system font_scale $font")
                shell("wm size ${size ?: "reset"}")
                shell("wm density ${density ?: "reset"}")
            }
        }
    }

    private fun applied(): Boolean {
        instrumentation.waitForIdleSync()
        val config = instrumentation.targetContext.resources.configuration
        return config.screenWidthDp == widthDp && abs(config.fontScale - fontScale) < 0.01f
    }
}
