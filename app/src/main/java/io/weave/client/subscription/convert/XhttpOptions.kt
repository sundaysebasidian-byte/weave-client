package io.weave.client.subscription.convert

/** Translates Xray's XHTTP settings, which links carry in `extra` and configurations in `xhttpSettings`. */
internal object XhttpOptions {
    private val NAMES = mapOf(
        "mode" to "mode",
        "xPaddingBytes" to "x-padding-bytes",
        "xPaddingKey" to "x-padding-key",
        "xPaddingHeader" to "x-padding-header",
        "xPaddingPlacement" to "x-padding-placement",
        "xPaddingMethod" to "x-padding-method",
        "uplinkHTTPMethod" to "uplink-http-method",
        "uplinkHttpMethod" to "uplink-http-method",
        "sessionPlacement" to "session-placement",
        "sessionIDPlacement" to "session-placement",
        "sessionKey" to "session-key",
        "sessionIDKey" to "session-key",
        "sessionIDTable" to "session-table",
        "sessionIDLength" to "session-length",
        "seqPlacement" to "seq-placement",
        "seqKey" to "seq-key",
        "uplinkDataPlacement" to "uplink-data-placement",
        "uplinkDataKey" to "uplink-data-key",
        "uplinkChunkSize" to "uplink-chunk-size",
        "scMaxEachPostBytes" to "sc-max-each-post-bytes",
        "scMinPostsIntervalMs" to "sc-min-posts-interval-ms",
    )
    private val REUSE = mapOf(
        "maxConcurrency" to "max-concurrency",
        "maxConnections" to "max-connections",
        "cMaxReuseTimes" to "c-max-reuse-times",
        "hMaxRequestTimes" to "h-max-request-times",
        "hMaxReusableSecs" to "h-max-reusable-secs",
    )

    fun read(settings: Fields, node: ProxyNode): Map<String, Any?> = buildMap {
        for ((source, target) in NAMES) range(settings[source])?.let { put(target, it) }
        if (settings.flag("noGRPCHeader")) put("no-grpc-header", true)
        if (settings.flag("xPaddingObfsMode")) put("x-padding-obfs-mode", true)
        settings.obj("xmux")?.let { put("reuse-settings", reuse(it)) }
        settings.obj("downloadSettings")?.let { put("download-settings", download(it, node)) }
    }

    private fun reuse(settings: Fields): Map<String, Any?> = buildMap {
        for ((source, target) in REUSE) range(settings[source])?.let { put(target, it) }
        settings.int("hKeepAlivePeriod")?.let { put("h-keep-alive-period", it) }
    }

    /** Downloads may use another server, so this is a small node of its own. */
    private fun download(stream: Fields, node: ProxyNode): Map<String, Any?> = buildMap {
        put("server", stream.text("address"))
        put("port", stream.int("port"))
        XrayReader.tls(stream)?.let { tls ->
            put("tls", true)
            put("servername", tls.serverName)
            putAll(tls.fields(node))
        }
        val settings = stream.obj("xhttpSettings") ?: stream.obj("splithttpSettings") ?: return@buildMap
        put("path", settings.text("path"))
        put("host", settings.text("host"))
        put("headers", settings.obj("headers")?.headers())
        (settings.obj("extra")?.obj("xmux") ?: settings.obj("xmux"))?.let { put("reuse-settings", reuse(it)) }
    }

    /** Xray writes numbers, "1-10" and {"from":1,"to":10} interchangeably. */
    private fun range(value: Any?): String? = when (value) {
        is Map<*, *> -> "${value["from"] ?: return null}-${value["to"] ?: return null}"
        else -> mapOf("value" to value).text("value")
    }
}
