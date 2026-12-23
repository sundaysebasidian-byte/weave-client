package io.weave.client.core.engine

import android.content.Context
import io.weave.client.routing.RuleSetParser
import java.io.File

/**
 * A Tailscale node keeps its machine identity on disk. The core's default is one shared directory,
 * where a second node would take over the first one's identity, and a path written by a provider
 * could point anywhere, so every node gets its own directory below the core's home.
 */
internal object TailscaleState {
    private const val ROOT = "tailscale"

    fun isolate(subscriptionId: String, node: Map<String, Any?>): Map<String, Any?> {
        if (node["type"] != "tailscale") return node
        val name = RuleSetParser.sha256Bytes(node["name"].toString().toByteArray()).take(16)
        return node + ("state-dir" to "$ROOT/$subscriptionId/$name")
    }

    /** The identity must not outlive the subscription it came with. */
    fun forget(context: Context, subscriptionId: String) {
        val root = File(File(context.filesDir, "mihomo"), ROOT)
        val directory = File(root, subscriptionId)
        if (directory.parentFile == root && directory.name == subscriptionId) directory.deleteRecursively()
    }
}
