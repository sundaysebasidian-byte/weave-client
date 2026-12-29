package io.weave.client.data

import io.weave.client.routing.NodeRef
import java.util.UUID

internal data class DecodedGrantScope(val node: NodeRef?, val groupId: String?, val hotspotAddress: String?)

/** A malformed non-null restriction is not an automatic grant. Current and legacy nulls are explicit. */
internal fun decodeGrantScope(
    nodeValue: Any?, groupValue: Any?, hotspotValue: Any?, jsonNull: Any,
    readNode: (Any) -> NodeRef?,
): DecodedGrantScope {
    val node = if (nodeValue == null || nodeValue === jsonNull) null else requireNotNull(readNode(nodeValue))
    val group = if (groupValue == null || groupValue === jsonNull) null else {
        require(groupValue is String)
        require(node == null && UUID.fromString(groupValue).toString() == groupValue)
        groupValue
    }
    // The writer omits the hotspot key for ordinary grants, and writes a string for scoped grants.
    val hotspot = if (hotspotValue == null) null else {
        require(hotspotValue is String)
        hotspotValue
    }
    return DecodedGrantScope(node, group, hotspot)
}
