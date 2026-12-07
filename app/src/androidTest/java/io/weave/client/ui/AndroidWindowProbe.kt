package io.weave.client.ui

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry

/** Focus and IME state, only on test emulators and only commands with explicitly fixed selectors. */
internal fun androidWindowProbe(): String {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    if (InstrumentationRegistry.getArguments().getString("isolatedLocalHistoryTest") != "true") {
        return "diagnostics unavailable outside the isolated suite"
    }
    return listOf(
        "settings get secure default_input_method" to Regex(".*"),
        "settings get secure show_ime_with_hard_keyboard" to Regex("[01]|null"),
        "dumpsys window windows" to Regex(".*(?:mCurrentFocus|mFocusedApp|mImeInputTarget|mImeLayeringTarget).*"),
        "dumpsys input_method" to Regex(".*(?:mCurMethodId|mCurFocusedWindow|mInputShown|mShowRequested).*"),
    ).joinToString(" | ") { (command, relevant) ->
        runCatching {
            val fd = instrumentation.uiAutomation.executeShellCommand(command)
            ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().useLines { lines ->
                lines.filter { relevant.matches(it.trim()) }.take(10)
                    .joinToString("; ") { it.trim().take(200) }
            }
        }.getOrDefault("unavailable")
    }
}
