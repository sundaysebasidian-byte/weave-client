package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription

/** First exact visible owner, without constructing a terminal alias for every catalog row. */
internal fun connectionRuleObservedNode(last: String?, nodes: List<ProxyNode>): ProxyNode? {
    if (last == null || !last.startsWith("node.")) return null
    return nodes.firstOrNull {
        val subscription = it.subscriptionId
        val node = it.id
        last.length.toLong() == 6L + subscription.length + node.length &&
            last.startsWith(subscription, 5) &&
            last[5 + subscription.length] == '.' &&
            last.startsWith(node, 6 + subscription.length)
    }
}

internal fun connectionRuleObservedSubscription(last: String?, sources: List<Subscription>): Subscription? {
    if (last == null || !last.startsWith("sub.") || !last.endsWith(".auto")) return null
    return sources.firstOrNull {
        last.length.toLong() == 9L + it.id.length && last.startsWith(it.id, 4)
    }
}
