package io.weave.client.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** Only synthetic inputs and only when the isolated CI harness requests a capture. */
internal fun captureUxJourney(node: SemanticsNodeInteraction, name: String) {
    if (InstrumentationRegistry.getArguments().getString("captureUi") != "true") return
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    File(context.cacheDir, name).outputStream().use {
        check(node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
    }
}
