package io.weave.client

import androidx.test.platform.app.InstrumentationRegistry

/** Hang watchdogs only: the hosted Intel guest can be dozens of times slower than a local emulator. */
internal fun watchdogMillis(local: Long, hosted: Long): Long =
    if (InstrumentationRegistry.getArguments().getString("weaveHostedSlowTiming") == "1") hosted else local
