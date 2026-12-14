package io.weave.client.routing

import android.content.Context
import io.weave.client.data.NetworkProfileStore
import io.weave.client.data.ProfileStorage
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.subscription.SubscriptionRepository

internal class ClashOverlayStore(private val app: Context, private val repository: SubscriptionRepository) {
    private val groups = CustomProxyGroupStore(app)
    private val rules = LocalRouteRuleStore(app)
    private val profiles = NetworkProfileStore(app)
    private val settings = RuntimeSettingsStore(app)

    class Review(val additions: ClashRouteOverlay, val previous: State, val fingerprint: String)
    class State(val groups: List<CustomProxyGroup>, val rules: List<LocalRouteRule>, val profiles: NetworkProfiles)
    class Undo(val state: State, val fingerprint: String)

    fun preview(source: String): Review {
        val before = ProfileStorage.access(app) {
            val (subscriptions, nodes) = repository.loadSnapshot()
            val ids = subscriptions.filter { it.enabled && it.hasRuntimePayload }.mapTo(hashSetOf()) { it.id }
            val state = State(groups.snapshot(), rules.snapshot(), profiles.read().profiles)
            val fingerprint = ProfileStorage.fingerprint(app)
            val preferences = settings.networkPreferences()
            val usable = nodes.filter { it.subscriptionId in ids }
            // Parsing untrusted YAML must not occupy the cross-process profile lock.
            return@access { Review(ClashRouteOverlay.parse(source, usable, preferences), state, fingerprint) }
        }
        return before()
    }

    fun apply(plan: Review, selection: ClashRouteOverlay.Selection): Undo {
        val delta = plan.additions.selected(selection)
        require(delta.groups.isNotEmpty() || delta.rules.isNotEmpty() || delta.dns.isNotEmpty())
        val base = plan.previous
        val mergedGroups = base.groups + delta.groups
        require(mergedGroups.size <= CustomProxyGroupValidator.MAX_GROUPS)
        require(mergedGroups.distinctBy { it.name }.size == mergedGroups.size)
        val mergedRules = base.rules + delta.rules
        require(mergedRules.size <= LocalRouteRuleValidator.MAX_RULES)
        val selectors = base.rules.mapTo(hashSetOf()) { it.type to it.value }
        require(delta.rules.all { selectors.add(it.type to it.value) })
        val merged = State(mergedGroups, mergedRules, base.profiles.copy(dns = base.profiles.dns + delta.dns))
        return Undo(base, publish(merged, plan.fingerprint))
    }

    fun undo(receipt: Undo) { publish(receipt.state, receipt.fingerprint) }

    private fun publish(state: State, fingerprint: String): String = ProfileStorage.access(app) {
        check(ProfileStorage.fingerprint(app) == fingerprint)
        val expected = profiles.read()
        ProfileStorage.editProfile(app, expected.epoch) {
            if (groups.snapshot() != state.groups) groups.save(state.groups)
            if (rules.snapshot() != state.rules) rules.save(state.rules)
            if (expected.profiles != state.profiles) profiles.save(expected, state.profiles)
            ProfileStorage.fingerprint(app)
        }
    }
}
