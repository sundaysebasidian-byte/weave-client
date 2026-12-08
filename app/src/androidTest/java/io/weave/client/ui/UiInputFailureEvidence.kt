package io.weave.client.ui

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** Hosted, synthetic fixture only. Capture the failure before the test rule closes its window. */
internal fun withUiInputFailureEvidence(checkpoint: () -> String, action: () -> Unit) {
    try {
        action()
    } catch (failure: ComposeTimeoutException) {
        preserveUiInputEvidence(checkpoint, failure)
        throw failure
    } catch (failure: AssertionError) {
        preserveUiInputEvidence(checkpoint, failure)
        throw failure
    } catch (failure: RuntimeException) {
        preserveUiInputEvidence(checkpoint, failure)
        throw failure
    }
}

private fun preserveUiInputEvidence(checkpoint: () -> String, failure: Throwable) {
    val args = InstrumentationRegistry.getArguments()
    if (args.getString("qaPhase") != "settings-nav" || args.getString("weaveIsolatedEmulator") != "1") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    try {
        val label = checkpoint()
        val root = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
        val folder = File(root, "qa/input-failure")
        check(folder.mkdirs() || folder.isDirectory)
        val stem = label.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(80)
        val ui = instrumentation.uiAutomation
        val screenshot = runCatching {
            ui.takeScreenshot()?.let { image ->
                try {
                    File(folder, "$stem.png").outputStream().use {
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally {
                    image.recycle()
                }
            }
        }
        File(folder, "$stem.txt").bufferedWriter().use { out ->
            out.appendLine(label)
            out.appendLine("${failure.javaClass.simpleName}: ${failure.message}")
            screenshot.exceptionOrNull()?.let { out.appendLine("Screenshot: ${it.javaClass.simpleName}") }
            for (scope in listOf("windows", "displays")) {
                out.appendLine("dumpsys window $scope")
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("dumpsys -t 3 window $scope"))
                        .bufferedReader().useLines { lines ->
                            lines.filter {
                                it.contains("mCurrentFocus") || it.contains("mFocusedApp") ||
                                    it.contains("imeLayeringTarget") || it.contains("imeInputTarget") ||
                                    it.contains("imeControlTarget") || it.contains("Window #") ||
                                    it.contains("type=ime")
                            }.take(80).forEach { out.appendLine(it.trim()) }
                        }
                } catch (error: Exception) {
                    out.appendLine("Unavailable: ${error.javaClass.simpleName}")
                }
            }
        }
    } catch (error: Exception) {
        Log.w("WeaveUiInputQA", "Input evidence unavailable; keeping the original failure", error)
    }
}
