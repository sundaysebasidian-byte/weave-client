package io.weave.client.ui

import io.weave.client.core.engine.MihomoFeatureCompiler

/** Preserve an overflow character so a paste cannot turn into an acceptable shorter URL. */
internal fun capCustomDnsDraft(input: String): String =
    input.take(MihomoFeatureCompiler.MAX_CUSTOM_DNS_INPUT + 1)
