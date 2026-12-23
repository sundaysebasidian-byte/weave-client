package io.weave.client

import android.os.Build

/** True on every Android emulator image, including the plain AOSP one on GitHub, and never on a phone. */
internal fun onEmulator(): Boolean = Build.HARDWARE == "ranchu"
