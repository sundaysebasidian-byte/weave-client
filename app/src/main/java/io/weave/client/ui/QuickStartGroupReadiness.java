package io.weave.client.ui;

import io.weave.client.domain.ProxyNode;
import io.weave.client.routing.NodeRef;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A saved group is ready only when every reference still resolves, just like runtime validation. */
final class QuickStartGroupReadiness {
    private QuickStartGroupReadiness() {}

    static boolean hasUsableTargets(List<ProxyNode> nodes, List<NodeRef> members, List<NodeRef> hops) {
        if (members.isEmpty()) return false;
        if (members.size() == 1 && hops.isEmpty()) {
            NodeRef only = members.get(0);
            for (ProxyNode node : nodes) {
                if (node.getId().equals(only.getNodeId())
                        && node.getSubscriptionId().equals(only.getSubscriptionId())) return true;
            }
            return false;
        }
        Map<String, Set<String>> missing = new HashMap<>();
        int remaining = 0;
        for (NodeRef member : members) {
            if (missing.computeIfAbsent(member.getSubscriptionId(), key -> new HashSet<>()).add(member.getNodeId())) {
                remaining++;
            }
        }
        for (NodeRef hop : hops) {
            if (missing.computeIfAbsent(hop.getSubscriptionId(), key -> new HashSet<>()).add(hop.getNodeId())) {
                remaining++;
            }
        }

        for (ProxyNode node : nodes) {
            Set<String> required = missing.get(node.getSubscriptionId());
            if (required != null && required.remove(node.getId()) && --remaining == 0) return true;
        }
        return false;
    }
}
