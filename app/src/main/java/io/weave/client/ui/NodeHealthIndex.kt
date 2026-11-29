package io.weave.client.ui

import io.weave.client.core.engine.NodeHealthSnapshot
import java.util.function.BiFunction

/** Core results carry raw provider names. Decorative display names are not unique identities. */
internal class NodeHealthIndex(snapshots: List<NodeHealthSnapshot>) {
    private val byRawName = HashMap<String, Any>(snapshots.size + snapshots.size / 3 + 1).apply {
        for (snapshot in snapshots) {
            // A duplicate must remain unassignable even after a third result. A non-null
            // sentinel lets merge do one lookup and retains that ambiguity for later hits.
            merge(snapshot.name, snapshot, markAmbiguous)
        }
    }

    val isEmpty: Boolean get() = byRawName.isEmpty()

    operator fun get(rawName: String): NodeHealthSnapshot? = byRawName[rawName] as? NodeHealthSnapshot

    private object Ambiguous

    private companion object {
        val markAmbiguous = BiFunction<Any, Any, Any> { _, _ -> Ambiguous }
    }
}
