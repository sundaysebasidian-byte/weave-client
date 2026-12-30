package io.weave.client.data

import android.content.Context
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.NodeRef
import io.weave.client.subscription.SubscriptionSecretStore
import java.util.UUID
import org.json.JSONObject

internal const val FALLBACK_KEY = "fixed_node_fallback"
internal const val FALLBACK_RECORD = "fixed_node_change"

internal data class NodeFallback(
    val primary: NodeRef,
    val spare: NodeRef,
    val automatic: Boolean = false,
    val token: String = UUID.randomUUID().toString(),
) {
    init { require(primary != spare) }

    fun encode(epoch: String, time: Long = 0L): String = JSONObject()
        .put("epoch", epoch).put("primary", primary.subscriptionId).put("from", primary.nodeId)
        .put("provider", spare.subscriptionId).put("to", spare.nodeId).put("automatic", automatic)
        .put("token", token).put("time", time).toString()

    companion object {
        fun read(json: JSONObject): NodeFallback {
            // Never coerce a damaged stored identity or affirmative automatic consent.
            // A missing/malformed flag may preserve a manual plan, but only literal true
            // grants automatic switching; a new explicit edit can restore that consent.
            fun identity(key: String): String =
                (json.opt(key) as? String)?.takeIf(String::isNotBlank)
                    ?: throw IllegalArgumentException("invalid fallback identity")
            return NodeFallback(
                NodeRef(identity("primary"), identity("from")),
                NodeRef(identity("provider"), identity("to")),
                (json.opt("automatic") as? Boolean) == true, identity("token"),
            )
        }
    }
}

internal fun RouteTarget?.fixedRef(): NodeRef? {
    if (this?.kind != RouteKind.FIXED) return null
    return NodeRef(subscriptionId ?: return null, nodeId ?: return null)
}

internal data class FallbackState(val epoch: String, val plan: NodeFallback?, val last: NodeFallback?, val time: Long)

/** Reads are lazy: the service also constructs its collaborators while holding the profile lock. */
internal class FallbackStore(private val context: Context) {
    private val settings = RuntimeSettingsStore(context)
    private val preferences get() = context.crossProcessPreferences(RUNTIME_SETTINGS_NAME)
    private val catalog by lazy { SubscriptionSecretStore(context) }

    fun read(): FallbackState = ProfileStorage.access(context) {
        val epoch = ProfileStorage.restoreEpoch(context)
        val prefs = preferences
        fun current(key: String) = prefs.getString(key, null)?.let(::JSONObject)?.takeIf { it.getString("epoch") == epoch }
        val last = current(FALLBACK_RECORD)
        FallbackState(epoch, current(FALLBACK_KEY)?.let(NodeFallback::read), last?.let(NodeFallback::read),
            last?.optLong("time") ?: 0L)
    }

    fun activePlan(): NodeFallback? = ProfileStorage.access(context) {
        read().plan?.takeIf { plan ->
            settings.defaultRouteTarget().fixedRef() == plan.primary &&
                settings.routingMode() != RoutingMode.DIRECT && available(plan.spare)
        }
    }

    private fun available(ref: NodeRef): Boolean {
        val source = catalog.get(ref.subscriptionId) ?: return false
        val node = source.nodes.singleOrNull { it.id == ref.nodeId } ?: return false
        return source.hasPayload && !source.optionsUnreadable && !source.options.hides(node)
    }

    fun configure(before: FallbackState, primary: NodeRef, spare: NodeRef?, automatic: Boolean) =
        ProfileStorage.withCurrentEpoch(context, before.epoch) {
            check(read() == before && settings.defaultRouteTarget().fixedRef() == primary)
            val plan = spare?.let {
                check(available(it))
                NodeFallback(primary, it, automatic)
            }
            check(preferences.edit().putString(FALLBACK_KEY, plan?.encode(before.epoch)).commit())
            read()
        }

    /** Commit the new default, consume the one-way plan and record the choice in one edit. */
    fun switch(plan: NodeFallback, automatic: Boolean, now: Long, stillFailing: () -> Boolean): Boolean =
        ProfileStorage.access(context) {
            val current = read()
            if (current.plan != plan || settings.defaultRouteTarget().fixedRef() != plan.primary ||
                settings.routingMode() == RoutingMode.DIRECT || automatic && !plan.automatic ||
                !available(plan.spare) || !stillFailing()) return@access false
            settings.commitFallback(plan.copy(automatic = automatic), current.epoch, now)
            true
        }
}
