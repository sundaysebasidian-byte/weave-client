package io.weave.client.ui

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class AppIconCacheDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun warmReentryAndSizeChangeNeverReuseAnotherKeysBitmap() {
        val valid = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        val packageName = mutableStateOf(valid)
        val size = mutableStateOf(23.dp)
        val visible = mutableStateOf(true)
        val image = AtomicReference<ImageBitmap?>()
        compose.setContent {
            val current = if (visible.value) rememberAppIcon(packageName.value, size.value) else null
            SideEffect { image.set(current) }
        }
        compose.waitUntil(5_000) { image.get() != null }
        val initial = checkNotNull(image.get())
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        assertNull(image.get())
        compose.runOnIdle { visible.value = true }
        compose.waitUntil(5_000) { image.get() != null }
        assertSame(initial, image.get())
        compose.runOnIdle { size.value = 47.dp }
        compose.waitUntil(5_000) { image.get()?.width?.let { it != initial.width } == true }
        assertNotEquals(initial.width, checkNotNull(image.get()).width)
        compose.runOnIdle { packageName.value = "io.weave.fixture.absent" }
        compose.waitForIdle()
        assertNull(image.get())
    }
}
