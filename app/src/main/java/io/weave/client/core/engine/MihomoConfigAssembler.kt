package io.weave.client.core.engine

import android.content.Context
import io.weave.client.core.diagnostics.PrivacyConfiguration
import io.weave.client.core.vpn.RuntimeFailure
import io.weave.client.core.vpn.LanProxyAddresses
import io.weave.client.core.vpn.RuntimeFailureException
import io.weave.client.core.vpn.fail
import io.weave.client.domain.AppRoute
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.subscription.StoredSubscription
import io.weave.client.subscription.StoredNode
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.subscription.ClashYamlCodec
import io.weave.client.policy.PolicyPackCompiler
import io.weave.client.policy.PolicyPackStore
import io.weave.client.routing.CustomGroupStrategy
import io.weave.client.routing.eligibleForAutomaticUse
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.CustomProxyGroupStore
import io.weave.client.routing.CustomProxyGroupValidator
import io.weave.client.routing.NodeRef
import io.weave.client.data.LanShareGrantStore
import io.weave.client.routing.LocalRouteRuleStore
import io.weave.client.routing.RemoteRuleSetStore
import io.weave.client.routing.RuleSetCompiler
import io.weave.client.routing.ServiceCatalogStore
import io.weave.client.routing.ServiceExitStore
import io.weave.client.routing.ServiceRuleCompiler

internal fun mihomoProviderName(subscriptionId: String) =
    "provider_${subscriptionId.filter(Char::isLetterOrDigit)}"

internal fun mihomoNodePrefix(subscriptionId: String) = "weave:${subscriptionId.take(8)}:"

data class AssembledMihomoConfig(
    val yaml: String,
    internal val subscriptionIds: Set<String>,
    val requiredNodeGroups: Set<String>,
    val privacy: PrivacyConfiguration,
    /** Identities in this exact private runtime config, never passwords. */
    val installedShareGrantUsers: Set<String> = emptySet(),
    val configuredGrantReceipts: Set<String> = emptySet(),
    /** Names of nodes left out because the bundled core refuses them. */
    val refusedNodes: List<String> = emptyList(),
    /** The user's own configuration is part of [yaml] and may be the reason that the core refuses it. */
    val overridden: Boolean = false,
    val firstLocalRule: Int = -1,
    val localRuleIds: List<String> = emptyList(),
    val localRevision: String = "",
    internal val processLookupOff: Boolean = false,
) {
    val usableSubscriptions: Int get() = subscriptionIds.size
}

/**
 * Builds a minimal Mihomo control plane around encrypted Clash providers.
 *
 * Provider payloads are decrypted only for the inline configuration passed to the core.
 * URI lists, sing-box JSON and basic V2Ray JSON are normalized at the import boundary (and lazily for records from
 * older builds) so a stale pre-converter subscription cannot silently enter the runtime.
 */
class MihomoConfigAssembler(
    context: Context,
    private val secretStore: SubscriptionSecretStore = SubscriptionSecretStore(context),
    private val routeCompiler: RouteConfigCompiler = RouteConfigCompiler(),
) {
    private val payloadParser = SubscriptionPayloadParser()
    private val nodeScreen = CoreNodeScreen()
    private val appContext = context.applicationContext
    private val policyPackStore = PolicyPackStore(context)
    private val localRuleStore = LocalRouteRuleStore(context)
    private val settingsStore = io.weave.client.data.RuntimeSettingsStore(context)
    private val customGroupStore = CustomProxyGroupStore(context)
    private val ruleSetStore = RemoteRuleSetStore(context)
    private val serviceExitStore = ServiceExitStore(context)
    private val serviceCatalogStore = ServiceCatalogStore(context)
    private val overrideStore = ConfigOverrideStore(context)
    private val hotspotStore = io.weave.client.data.HotspotStore(context)

    private fun lanCredentials(): Pair<String, String> = settingsStore.lanProxyCredentials()

    /** Recheck membership only. Never decrypt payloads or accept a replacement with the same name. */
    internal fun sourcesStillPresent(config: AssembledMihomoConfig): Boolean {
        if (config.subscriptionIds.isEmpty()) return true
        return try {
            secretStore.withRuntimeSnapshot { it.containsAll(config.subscriptionIds) }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Finds the nodes to blame after the core refused [config]. On success, assembling again gives a
     * configuration without them, in which routes to them are blocked instead of falling through.
     */
    internal suspend fun excludeRefusedNodes(
        config: AssembledMihomoConfig, validate: suspend (String) -> Result<Unit>,
    ): Boolean {
        val nodes = secretStore.withRuntimeSnapshot { catalog ->
            config.subscriptionIds.associateWith { id -> payloadParser.runtimeNodes(catalog.payload(id)).map { TailscaleState.isolate(id, it) } }
        }
        return nodeScreen.screen(nodes, validate)
    }

    fun assemble(
        routes: List<AppRoute>,
        mode: RoutingMode,
        defaultTarget: RouteTarget? = null,
        packageUids: Map<String, Int> = emptyMap(),
        networkPreferences: NetworkPreferences = NetworkPreferences(),
        additionalSubscriptionIds: Set<String> = emptySet(),
        trustedShareAddresses: List<String>? = null,
        hotspotOnlyShare: Boolean = false,
        profile: io.weave.client.routing.ActiveNetworkProfile = io.weave.client.routing.ActiveNetworkProfile(),
        withOverride: Boolean = true,
    ): AssembledMihomoConfig = secretStore.withRuntimeSnapshot { catalog ->
        val subscriptions = catalog.records()
        // Parsed on demand and only once, since the refused nodes can only be told from the payload.
        val runtimeNodes = HashMap<String, List<Map<String, Any?>>>()
        fun runtimeNodesOf(id: String) = runtimeNodes.getOrPut(id) {
            nodeScreen.usable(id, payloadParser.runtimeNodes(catalog.payload(id)).map { TailscaleState.isolate(id, it) })
        }
        val usable = subscriptions.filter {
            it.hasPayload && (!nodeScreen.hasRefused(it.id) || runtimeNodesOf(it.id).isNotEmpty())
        }
        if (
            mode != RoutingMode.DIRECT &&
            defaultTarget?.kind != RouteKind.DIRECT &&
            usable.isEmpty()
        ) {
            if (subscriptions.any { nodeScreen.hasRefused(it.id) }) fail(RuntimeFailure.NODE_CONFIGURATION)
            throw RuntimeFailureException(
                RuntimeFailure.NO_SUBSCRIPTION,
                if (subscriptions.isEmpty()) {
                    "没有可用订阅，请先导入或选择直连"
                } else {
                    "已导入的订阅没有可用配置内容，请重新导入"
                },
            )
        }
        val byId = usable.associateBy(StoredSubscription::id)
        val override = if (!withOverride) null else try {
            overrideStore.read()?.takeIf { it.enabled }?.let { ConfigOverride.parse(it.text) }
        } catch (_: OverrideProblem) {
            fail(RuntimeFailure.OVERRIDE_CONFIGURATION)
        }
        // Names are how the user wrote them; a deleted or renamed one must not change the route silently.
        val overrideSources = override?.let { own ->
            if (own.usesAllSubscriptions) usable.filterNot(StoredSubscription::manualNode)
            else own.usedSubscriptions.map { name -> usable.firstOrNull { it.name == name } ?: fail(RuntimeFailure.OVERRIDE_CONFIGURATION) }
        }.orEmpty()
        val shareAddresses = if (networkPreferences.lanSharing) {
            (trustedShareAddresses ?: if (hotspotOnlyShare) emptyList() else LanProxyAddresses.current(appContext)).take(8)
        } else emptyList()
        val openLegacyShare = networkPreferences.lanSharing && !hotspotOnlyShare && trustedShareAddresses == null
        val restrictedShare = networkPreferences.lanSharing && trustedShareAddresses != null && shareAddresses.isNotEmpty()
        val shareGrants = if (shareAddresses.isEmpty()) emptyList() else {
            runCatching { LanShareGrantStore(appContext).active() }.getOrDefault(emptyList()).filter { grant ->
                if (hotspotOnlyShare) grant.hotspotAddress in shareAddresses else grant.hotspotAddress == null
            }
        }
        val nodesById = HashMap<String, Map<String, StoredNode>>()
        fun nodesOf(subscription: StoredSubscription) = nodesById.getOrPut(subscription.id) {
            val indexed = catalog.nodesById(subscription.id)
            if (!nodeScreen.hasRefused(subscription.id)) indexed else {
                val names = runtimeNodesOf(subscription.id).mapTo(hashSetOf()) { it["name"]?.toString() }
                indexed.filterValues { it.name in names }
            }
        }
        val savedGroups = if (mode == RoutingMode.DIRECT && shareGrants.none { it.groupId != null }) emptyList()
            else customGroupStore.list().map { group ->
                group.without { ref ->
                    nodeScreen.hasRefused(ref.subscriptionId) &&
                        byId[ref.subscriptionId]?.let { ref.nodeId in nodesOf(it) } != true
                }
            }
        val expanded = if (savedGroups.none(CustomProxyGroup::advanced)) null else {
            val indexed = mutableMapOf<String, Map<String, io.weave.client.routing.GroupNode>>()
            val graph = io.weave.client.routing.GroupMemberGraph(savedGroups) { id -> indexed.getOrPut(id) {
                byId[id]?.let { sub -> nodesOf(sub).mapValues { (_, n) -> io.weave.client.routing.GroupNode(n.id, n.name, n.protocol, sub.options.hides(n) || sub.options.exceedsLimit(n.name)) } }.orEmpty()
            } }
            savedGroups.mapNotNull { g -> graph.resolve(g.id)?.let { g.id to it } }.toMap()
        }
        val customGroups = expanded?.mapValues { it.value.group } ?: savedGroups.associateBy(CustomProxyGroup::id)
        val localDraft = readRuntimeLocalRules(mode, localRuleStore::snapshot)
        val exceptions = if (mode == RoutingMode.RULE) profile.rules else emptyList()
        val groupRefs = localDraft.filter { it.enabled }.mapNotNull { it.groupId } + exceptions.mapNotNull { it.group }
        val ruleGroups = groupRefs.distinct().mapNotNull { id ->
            val target = RouteTarget(RouteKind.GROUP, "", groupId = id)
            try { validateTarget("", target, byId, customGroups, ::nodesOf); target }
            catch (_: IllegalArgumentException) { null }
        }.toList()
        val checkedRoutes = if (mode != RoutingMode.RULE) emptyList() else routes.map { route ->
            try {
                validateTarget(route.appName, route.target, byId, customGroups, ::nodesOf)
                route
            } catch (_: IllegalArgumentException) {
                // A stale rule must block that app without falling through to the default exit
                // or preventing other applications from establishing the tunnel.
                route.copy(target = route.target.copy(kind = RouteKind.BLOCK))
            }
        }
        val overrideGroups = override?.outerGroups.orEmpty().associateWith { name ->
            val target = savedGroups.firstOrNull { it.name == name }?.let { RouteTarget(RouteKind.GROUP, "", groupId = it.id) }
            try {
                validateTarget("", requireNotNull(target), byId, customGroups, ::nodesOf)
                target
            } catch (_: IllegalArgumentException) {
                fail(RuntimeFailure.OVERRIDE_CONFIGURATION)
            }
        }
        val services = if (mode == RoutingMode.RULE) serviceExitStore.book() else io.weave.client.routing.ServiceBook()
        // Like an app route, a deleted exit blocks the service.
        fun checkedExit(target: RouteTarget): RouteTarget =
            try { validateTarget("", target, byId, customGroups, ::nodesOf); target }
            catch (_: IllegalArgumentException) { RouteTarget(RouteKind.BLOCK, "") }
        val serviceExits = services.exits.mapValues { checkedExit(it.value) }
        val customExits = services.custom.mapNotNull { service -> service.target?.let { service to checkedExit(it) } }
        val pinnedExits = exceptions.mapNotNull { it.pinned }.associateWith(::checkedExit)
        val allServiceTargets = serviceExits.values + customExits.map { it.second } + pinnedExits.values
        val shareTargets = shareGrants.associate { grant ->
            val target = grant.groupId?.let { RouteTarget(RouteKind.GROUP, "", groupId = it) }
                ?: grant.node?.let { RouteTarget(RouteKind.FIXED, "", it.subscriptionId, it.nodeId) }
            grant.user to if (target == null) null
            else runCatching { validateTarget("", target, byId, customGroups, ::nodesOf); target }
                .getOrElse { RouteTarget(RouteKind.BLOCK, "") }
        }
        // Present even while the hotspot is off, so that turning it on needs no reload. Like a share
        // grant, an exit that no longer exists blocks the hotspot instead of using another one.
        val hotspot = hotspotStore.read()
        val hotspotTarget = (hotspot.groupId?.let { RouteTarget(RouteKind.GROUP, "", groupId = it) }
            ?: hotspot.node?.let { RouteTarget(RouteKind.FIXED, "", it.subscriptionId, it.nodeId) })?.let { target ->
            try { validateTarget("", target, byId, customGroups, ::nodesOf); target }
            catch (_: IllegalArgumentException) { RouteTarget(RouteKind.BLOCK, "") }
        }
        val plan = MihomoRuntimePlanner.plan(
            routes = checkedRoutes,
            mode = mode,
            defaultTarget = defaultTarget,
            usableSubscriptionIds = usable.map(StoredSubscription::id),
            additionalSubscriptionIds = additionalSubscriptionIds + overrideSources.map(StoredSubscription::id),
            explicitOnlySubscriptionIds = usable.filter(StoredSubscription::manualNode).mapTo(mutableSetOf(), StoredSubscription::id),
            groupSubscriptions = expanded?.mapValues { it.value.subscriptions } ?: customGroups.mapValues { it.value.subscriptionIds },
            strategyScope = networkPreferences.strategyScope,
            sharedTargets = shareTargets.values.filterNotNull() + listOfNotNull(hotspotTarget) + ruleGroups + allServiceTargets + overrideGroups.values,
        )
        val neededGroups = expanded?.let { index -> plan.activeGroupIds.flatMapTo(linkedSetOf()) { index[it]?.groupIds.orEmpty() } }
            ?: plan.activeGroupIds
        val activeGroups = neededGroups.mapNotNull(customGroups::get).map { group ->
            group.eligibleForAutomaticUse { ref ->
                val source = byId[ref.subscriptionId] ?: fail(RuntimeFailure.NODES_NOT_LOADED)
                val node = nodesOf(source)[ref.nodeId] ?: fail(RuntimeFailure.NODES_NOT_LOADED)
                source.options.hides(node) || source.options.exceedsLimit(node.name)
            }
        }
        val effectiveDefaultTarget = plan.effectiveDefaultTarget
        val effectiveRoutes = plan.effectiveRoutes

        runCatching {
            effectiveDefaultTarget?.let { validateTarget("默认出口", it, byId, customGroups, ::nodesOf) }
        }.onFailure {
            if (effectiveDefaultTarget?.subscriptionId?.let(nodeScreen::hasRefused) == true) fail(RuntimeFailure.NODE_CONFIGURATION)
            throw RuntimeFailureException(RuntimeFailure.SUBSCRIPTION_MISSING, it.message.orEmpty())
        }
        val activeSubscriptions = usable.filter { it.id in plan.activeSubscriptionIds }
        fun fixedMember(node: NodeRef) = RouteTarget(RouteKind.FIXED, "", subscriptionId = node.subscriptionId, nodeId = node.nodeId)
        val selectable = activeGroups.filter { it.strategy == CustomGroupStrategy.SELECT }.flatMap { it.members }.map(::fixedMember)
        val fixedTargets = (effectiveRoutes.map(AppRoute::target) + listOfNotNull(effectiveDefaultTarget) +
            shareTargets.values.filterNotNull() + listOfNotNull(hotspotTarget) + allServiceTargets + selectable)
            .filter { it.kind == RouteKind.FIXED }
            .distinctBy(::fixedGroup)
        val selectedRefs = buildList {
            fixedTargets.forEach { target ->
                add(NodeRef(requireNotNull(target.subscriptionId), requireNotNull(target.nodeId)))
            }
            activeGroups.forEach { addAll(it.nodeRefs) }
        }.groupBy(NodeRef::subscriptionId)
        // Put the actual node objects in the validated configuration. A file provider can fail
        // Initial() after config validation succeeds and silently publish COMPATIBLE; inline
        // providers are parsed by the same native validation as the rest of the configuration.
        val nodesBySubscription = activeSubscriptions.associate { subscription ->
            val refs = selectedRefs[subscription.id]
            val keepAll = plan.usesCrossSubscriptionGroup || subscription.id in plan.automaticSubscriptionIds ||
                subscription.id in additionalSubscriptionIds || subscription in overrideSources || refs == null
            val catalogNodes = if (keepAll) null else nodesOf(subscription)
            val names = if (catalogNodes == null) null else refs.orEmpty().mapTo(hashSetOf()) { catalogNodes.getValue(it.nodeId).name }
            val nodes = projectRuntimeProvider(runtimeNodesOf(subscription.id), names)
            if (nodes.isEmpty()) fail(RuntimeFailure.NODES_NOT_LOADED)
            subscription.id to nodes
        }
        // Keep the provider intact for fixed routes, chains and explicit group members.
        // Only automatic groups use the exclusion list, with the same literal match as the UI.
        val automaticSources = activeSubscriptions.filterNot(StoredSubscription::manualNode)
        val excluded = automaticSources.associate { source ->
            val options = source.options
            val individual = if (options.hiddenIds.isEmpty()) emptySet() else
                options.hiddenIds.mapNotNullTo(hashSetOf()) { nodesOf(source)[it]?.name }
            val names = if (individual.isEmpty() && options.hiddenWords.isEmpty() && options.maxMultiplier == null) {
                emptyList()
            } else nodesBySubscription.getValue(source.id).mapNotNull { row ->
                row["name"]?.toString()?.takeIf { it in individual || options.hides(it) || options.exceedsLimit(it) }
            }
            source.id to names
        }
        fun StringBuilder.excludeNames(names: Map<String, List<String>>) {
            val expressions = names.filterValues { it.isNotEmpty() }.map { (id, entries) ->
                exactBody(mihomoNodePrefix(id)) + entries.joinToString("|", "(?:", ")") { exactBody(it) }
            }
            if (expressions.isNotEmpty()) appendLine("    exclude-filter: " +
                yamlString(expressions.joinToString("|", "^(?:", ")$")))
        }
        fun StringBuilder.blockEmptyGroup(name: String) {
            appendLine("  - name: ${yamlString(name)}")
            appendLine("    type: select")
            appendLine("    proxies: [REJECT]")
        }
        val chainSources = HashMap<String, Map<String, Map<String, Any?>>>()
        val providerDefinitions = linkedMapOf<String, Any?>()
        val siblingOutbounds = ArrayList<Map<String, Any?>>()
        activeSubscriptions.forEach { subscription ->
            val prefix = mihomoNodePrefix(subscription.id)
            val dialers = SiblingDialers(prefix, nodesBySubscription.getValue(subscription.id))
            val payload = dialers.resolve()
            siblingOutbounds += dialers.outbounds
            providerDefinitions[mihomoProviderName(subscription.id)] = mapOf(
                "type" to "inline",
                "payload" to payload,
                "override" to mapOf("additional-prefix" to prefix),
            )
        }
        fun sourceOf(ref: NodeRef): Map<String, Any?> {
            val subscription = byId.getValue(ref.subscriptionId)
            val node = nodesOf(subscription).getValue(ref.nodeId)
            val sources = chainSources.getOrPut(ref.subscriptionId) {
                buildMap {
                    for (source in nodesBySubscription.getValue(ref.subscriptionId)) {
                        source["name"]?.toString()?.let { putIfAbsent(it, source) }
                    }
                }
            }
            return sources[node.name] ?: fail(RuntimeFailure.NODES_NOT_LOADED)
        }

        val chainedGroups = activeGroups.filter { it.entry != null && it.members.isNotEmpty() }
        val chainOutbounds = siblingOutbounds + chainedGroups.flatMap { MihomoChain.outbounds(it, ::sourceOf) }
        chainedGroups.forEach { group ->
            val members = group.members.map { ref ->
                val subscription = byId.getValue(ref.subscriptionId)
                val node = nodesOf(subscription).getValue(ref.nodeId)
                (sourceOf(ref) - "dialer-proxy") + ("name" to mihomoNodePrefix(subscription.id) + node.name)
            }
            providerDefinitions[chainProviderName(group)] = mapOf(
                "type" to "inline",
                "payload" to members,
                "override" to mapOf(
                    "additional-prefix" to "chain:${group.id}:",
                    "dialer-proxy" to MihomoChain.exitDialer(group),
                ),
            )
        }
        val ruleSets = ruleSetStore.active()
        val ipMode = networkPreferences.ipv6Mode
        val ipv6Enabled = ipMode.ipv6Enabled
        val automaticGroupConfig = profile.tune(MihomoFeatureCompiler.automaticGroup(networkPreferences.automaticStrategy))
        val checkUrl = profile.url.takeIf { it.isNotBlank() }?.let(::yamlString) ?: HEALTH_CHECK_URL
        val dnsPolicy = MihomoFeatureCompiler.nameserverPolicy(networkPreferences)
        val dnsCompatibilityFallbacks = MihomoFeatureCompiler.dnsCompatibilityFallbacks(networkPreferences)
        val policyServers = MihomoFeatureCompiler.encryptedNameServers(networkPreferences) + dnsCompatibilityFallbacks
        fun serviceOutlet(target: RouteTarget) = when (target.kind) {
                RouteKind.AUTO -> if (plan.usesCrossSubscriptionGroup) CROSS_SUBSCRIPTION_GROUP else autoGroup(requireNotNull(target.subscriptionId))
                RouteKind.FIXED -> fixedGroup(target)
                RouteKind.GROUP -> CustomProxyGroupValidator.groupName(requireNotNull(target.groupId))
                RouteKind.DIRECT -> "DIRECT"
                RouteKind.BLOCK -> "REJECT"
            }
        val blocked = effectiveRoutes.filter { it.target.kind == RouteKind.BLOCK }.mapTo(hashSetOf()) { it.packageName }
        val exceptionGroups = ruleGroups.mapNotNullTo(hashSetOf()) { it.groupId }
        val exceptionRules = exceptions.mapNotNull { rule ->
            if (rule.app.isEmpty()) return@mapNotNull null
            val uid = packageUids[rule.app] ?: return@mapNotNull null
            if (rule.app in blocked) null else rule.compile(uid, exceptionGroups, rule.pinned?.let { serviceOutlet(pinnedExits.getValue(it)) })
        }
        val domainExceptions = exceptions.filter { it.app.isEmpty() }.map { rule ->
            rule.compile(0, exceptionGroups, rule.pinned?.let { serviceOutlet(pinnedExits.getValue(it)) })
        }
        val leadingRules = MihomoFeatureCompiler.leadingRules(networkPreferences)
        val shareRules = shareTargets.mapNotNull { (user, target) ->
            when (target?.kind) {
                RouteKind.FIXED -> "IN-USER,$user,${fixedGroup(target)}"
                RouteKind.GROUP -> "IN-USER,$user,${CustomProxyGroupValidator.groupName(requireNotNull(target.groupId))}"
                RouteKind.BLOCK -> "IN-USER,$user,REJECT"
                else -> null
            }
        } + when (hotspotTarget?.kind) {
            RouteKind.FIXED -> listOf("$HOTSPOT_INBOUND,${fixedGroup(hotspotTarget)}")
            RouteKind.GROUP -> listOf("$HOTSPOT_INBOUND,${CustomProxyGroupValidator.groupName(requireNotNull(hotspotTarget.groupId))}")
            RouteKind.BLOCK -> listOf("$HOTSPOT_INBOUND,REJECT")
            else -> emptyList()
        }
        val domesticDirectRules = MihomoFeatureCompiler.domesticDirectRules(networkPreferences)
        val offlinePolicyRules = PolicyPackCompiler.compile(policyPackStore.active())
        val localRules = io.weave.client.routing.LocalRuleCompiler.compile(localDraft, ruleGroups.mapNotNullTo(hashSetOf()) { it.groupId })

        val serviceCatalog = if (serviceExits.isEmpty()) null else serviceCatalogStore.read().catalog
        val serviceRules = serviceCatalog?.let {
            ServiceRuleCompiler.rules(serviceExits.mapValues { serviceOutlet(it.value) }, it)
        }.orEmpty() + customExits.flatMap { (service, target) -> service.rules(serviceOutlet(target)) }
        val overrideNames = object : ConfigOverride.Names {
            override fun group(name: String) = overrideGroups[name]?.groupId?.let(CustomProxyGroupValidator::groupName)
            override fun subscription(name: String) = overrideSources.firstOrNull { it.name == name }?.let { mihomoProviderName(it.id) }
            override val subscriptions = overrideSources.map { mihomoProviderName(it.id) }
        }
        // Block lists that the user added stay in front, so a service does not bring back its ads.
        val blockLists = ruleSets.takeWhile { !it.first.enabled || it.first.action == io.weave.client.routing.LocalRuleAction.REJECT }

        val requiredNodeGroups = linkedSetOf<String>()
        val grantReceipts = mutableSetOf<String>()
        var firstLocalRule = -1
        val following = RuleSetCompiler.rules(blockLists) + serviceRules +
            RuleSetCompiler.rules(ruleSets.drop(blockLists.size)) + domesticDirectRules
        val processLookupOff = effectiveRoutes.isEmpty() && exceptionRules.isEmpty()
        val yaml = buildString {
            appendLine("mode: rule")
            // Mihomo warning logs can include host/SNI context from failed dials. Keep only
            // actionable engine errors by default; the app's own diagnostics already reduce
            // failures to allowlisted categories without retaining endpoint text.
            appendLine("log-level: error")
            if (networkPreferences.systemHttpProxy || openLegacyShare) {
                appendLine("mixed-port: $MIXED_PORT")
            }
            if (openLegacyShare) {
                // Other devices must authenticate; loopback (this phone's own apps via the system
                // HTTP proxy) is exempt. Credentials are random and stored encrypted.
                val (user, password) = lanCredentials()
                appendLine("allow-lan: true")
                appendLine("bind-address: '*'")
                appendLine("lan-allowed-ips:")
                LanProxyAddresses.allowedNetworks.forEach { appendLine("  - $it") }
                appendLine("authentication:")
                appendLine("  - ${yamlString("$user:$password")}")
                appendLine("skip-auth-prefixes:")
                appendLine("  - 127.0.0.1/8")
                appendLine("  - ::1/128")
            } else {
                appendLine("allow-lan: false")
                appendLine("bind-address: 127.0.0.1")
            }
            if ((restrictedShare && !hotspotOnlyShare) || shareGrants.isNotEmpty()) {
                val listeners = buildList {
                    fun addListeners(prefix: String, port: Int, credentials: (String) -> List<Map<String, String>>) {
                        shareAddresses.distinct().forEachIndexed { index, address ->
                            val users = credentials(address)
                            if (users.isNotEmpty()) add(mapOf("name" to "$prefix-$index", "type" to "mixed", "listen" to address,
                                "port" to port, "udp" to false, "users" to users))
                        }
                    }
                    if (restrictedShare && !hotspotOnlyShare) {
                        val (user, password) = lanCredentials()
                        addListeners("weave-share-trusted", MIXED_PORT) { listOf(mapOf("username" to user, "password" to password)) }
                    }
                    if (shareGrants.isNotEmpty()) {
                        addListeners(if (restrictedShare) "weave-share-trusted-grants" else "weave-share-grants", LanShareGrantStore.PORT) { address ->
                            shareGrants.filter { !hotspotOnlyShare || it.hotspotAddress == address }
                                .map {
                                    grantReceipts += io.weave.client.core.share.ConfiguredGrant.receipt(address, it.user, it.password)
                                    mapOf("username" to it.user, "password" to it.password)
                                }
                        }
                    }
                }
                appendLine(ClashYamlCodec.write(mapOf("listeners" to listeners)).trimEnd())
            }
            appendLine("external-controller-unix: '${io.weave.client.core.diagnostics.PrivateCoreConnections.socketPath(appContext)}'")
            appendLine("ipv6: $ipv6Enabled")
            // The APK ships the CMFA/Mihomo .dat datasets. Keep the data mode stable even when
            // the user toggles CN direct routing; tying the file format to a routing switch can
            // make an otherwise valid profile look for an absent mmdb file after reload.
            appendLine("geodata-mode: true")
            appendLine("geodata-loader: memconservative")
            appendLine("unified-delay: true")
            // Match Mihomo/CMFA's robust address selection. A proxy hostname can legitimately
            // resolve to both IPv4 and IPv6 while only one family is usable on the current
            // carrier; concurrent dialing avoids pinning the whole tunnel to the dead family.
            appendLine("tcp-concurrent: true")
            // UID attribution is sufficient when there are no per-app rules. Avoid Mihomo's
            // process scanner in that common/newcomer path to reduce wakeups and retained process
            // metadata; strict discovery is enabled only when app-routing fallbacks need it.
            appendLine(
                "find-process-mode: ${if (processLookupOff) "off" else "strict"}",
            )
            appendLine("profile:")
            appendLine("  store-selected: false")
            appendLine("  store-fake-ip: false")
            appendLine("dns:")
            appendLine("  enable: true")
            appendLine("  ipv6: $ipv6Enabled")
            if (networkPreferences.usesFakeIp) {
                appendLine("  enhanced-mode: fake-ip")
                appendLine("  fake-ip-range: 198.18.0.1/16")
                appendLine("  fake-ip-filter-mode: blacklist")
                appendLine("  fake-ip-filter:")
                val exceptionsForDns = profile.dns.filter { it.realAddress }.map { "+." + it.domain }
                (MihomoFeatureCompiler.fakeIpFilter(networkPreferences) + exceptionsForDns).distinct().forEach { entry ->
                    appendLine("    - ${yamlString(entry)}")
                }
            } else {
                appendLine("  enhanced-mode: redir-host")
            }
            fun dnsServers(servers: List<String>, indent: String = "    ") {
                for (server in servers) {
                    appendLine("$indent- " + yamlString(MihomoFeatureCompiler.resolverForMode(server, ipMode)))
                }
            }
            // Keep private/local discovery and (when enabled) mainland domains on real addresses.
            // With a fake destination such as 198.18.x.x, GEOIP,CN cannot classify an IP-only or
            // QUIC flow. The real-IP CN exception makes the GEOIP fallback effective while the
            // VPN TUN still captures the connection. Overseas domains remain fake-IP so their
            // original host is available to the proxy rules.
            val customPolicies = profile.dns.filter { it.resolver != null }.sortedByDescending { it.domain.length }
            if (dnsPolicy.isNotEmpty() || customPolicies.isNotEmpty()) {
                appendLine("  nameserver-policy:")
                customPolicies.forEach { item ->
                    appendLine("    " + yamlString("+." + item.domain) + ":")
                    dnsServers(item.nameServers(networkPreferences), "      ")
                }
                dnsPolicy.forEach { (rule, endpoints) ->
                    appendLine("    $rule:")
                    dnsServers(endpoints, "      ")
                }
                appendLine("  direct-nameserver:")
                dnsServers(dnsPolicy.values.firstOrNull() ?: policyServers)
                appendLine("  direct-nameserver-follow-policy: true")
            }
            appendLine("  default-nameserver:")
            networkPreferences.bootstrapDns.serversFor(ipMode).forEach { appendLine("    - ${yamlString(it)}") }
            if (networkPreferences.dnsProfile == io.weave.client.domain.DnsProfile.CUSTOM && policyServers.size in 3..6) {
                appendLine("  weave-adaptive: true")
            }
            appendLine("  nameserver:")
            // Keep the selected resolver first, but make the mainland-compatible encrypted
            // resolvers available to every query class (including TXT/PTR). Mihomo's separate
            // fallback block is geo-aware and does not always participate in those queries;
            // putting the same safe set here prevents a non-critical Quad9/Cloudflare timeout
            // from delaying WebView bootstrap or proxy health checks.
            dnsServers(policyServers)
            if (dnsCompatibilityFallbacks.isNotEmpty()) {
                // Overseas encrypted endpoints are not reliably reachable from every mainland
                // carrier. Mihomo queries these encrypted fallbacks when the selected resolver
                // times out; local reject rules continue to cover the bundled ad/family set.
                appendLine("  fallback:")
                dnsServers(dnsCompatibilityFallbacks)
                appendLine("  fallback-filter:")
                appendLine("    geoip: true")
                appendLine("    geoip-code: CN")
            }
            // Only resolver hostnames use the configured bootstrap addresses.
            appendLine("  proxy-server-nameserver:")
            dnsServers(policyServers)
            // Preserve the original host for fake-IP connections and recover SNI/HTTP hosts for
            // clients that connect using a literal address. This is local inspection only; no
            // sniffed host is exported from the app.
            appendLine("sniffer:")
            appendLine("  enable: true")
            // Do not force redir-host mappings onto every sniffed connection. In particular, a
            // stale mapping during Wi‑Fi/cellular handover can send a healthy HTTPS flow to an old
            // address. Fake-IP and the explicit CN policy already preserve the routing context.
            appendLine("  force-dns-mapping: false")
            appendLine("  parse-pure-ip: true")
            // Use the sniffed host for rule matching, but never replace the actual destination;
            // this avoids a fake-IP re-resolution loop for proxy endpoints and literal-IP apps.
            appendLine("  override-destination: false")
            appendLine("  sniff:")
            appendLine("    TLS:")
            appendLine("      ports: [443, 8443]")
            appendLine("    HTTP:")
            appendLine("      ports: [80, 8080-8880]")
            appendLine("    QUIC:")
            appendLine("      ports: [443, 8443]")
            // CMFA rejects profiles that contain neither an explicit proxy nor a provider,
            // even though Mihomo itself exposes the built-in DIRECT outbound.
            if (chainOutbounds.isEmpty()) {
                appendLine("proxies:")
                appendLine("  - name: $EXPLICIT_DIRECT_PROXY")
                appendLine("    type: direct")
            } else {
                val direct = mapOf("name" to EXPLICIT_DIRECT_PROXY, "type" to "direct")
                appendLine(ClashYamlCodec.write(mapOf("proxies" to (listOf(direct) + chainOutbounds))).trimEnd())
            }

            if (providerDefinitions.isNotEmpty()) {
                appendLine(ClashYamlCodec.write(mapOf("proxy-providers" to providerDefinitions)).trimEnd())
            }
            val ruleProviders = RuleSetCompiler.providers(ruleSets, ::yamlString)
            append(ruleProviders)
            if (serviceCatalog != null) {
                if (ruleProviders.isEmpty()) appendLine("rule-providers:")
                append(ServiceRuleCompiler.providers(serviceExits.keys, serviceCatalog))
            }

            appendLine("proxy-groups:")
            automaticSources.forEach { subscription ->
                val hidden = excluded.getValue(subscription.id)
                if (hidden.size == nodesBySubscription.getValue(subscription.id).size) {
                    blockEmptyGroup(autoGroup(subscription.id))
                    return@forEach
                }
                // A subscription referenced only by a fixed route still gets an automatic group
                // in the profile (it keeps switching back to automatic cheap), but that group is
                // not on the active data path.  Do not let a slow/unsupported URL-test group
                // block a valid explicitly selected node from starting the tunnel.
                if (subscription.id in plan.automaticSubscriptionIds) {
                    requiredNodeGroups += autoGroup(subscription.id)
                }
                appendLine("  - name: ${yamlString(autoGroup(subscription.id))}")
                appendLine("    type: ${automaticGroupConfig.type}")
                appendLine("    use:")
                appendLine("      - ${yamlString(mihomoProviderName(subscription.id))}")
                if (hidden.isNotEmpty()) excludeNames(mapOf(subscription.id to hidden))
                // Use the same lightweight HTTP connectivity probe as CMFA. The probe itself is
                // sent through the selected proxy; HTTPS here adds a second TLS/DNS failure mode
                // on mainland/mobile networks and can evict an otherwise healthy node.
                appendLine("    url: $checkUrl")
                // Keep the automatic choice fresh without probing continuously. A bounded
                // timeout and a low failure threshold make dead nodes leave the candidate set
                // quickly, while lazy=true avoids waking unused subscriptions.
                appendLine("    interval: ${automaticGroupConfig.intervalSeconds}")
                appendLine("    timeout: ${automaticGroupConfig.timeoutMs}")
                appendLine("    max-failed-times: ${automaticGroupConfig.maxFailedTimes}")
                appendLine("    expected-status: 204")
                automaticGroupConfig.tolerance?.let {
                    appendLine("    tolerance: $it")
                }
                automaticGroupConfig.strategy?.let {
                    appendLine("    strategy: $it")
                }
                appendLine("    lazy: true")
            }
            val allHidden = automaticSources.all { excluded.getValue(it.id).size == nodesBySubscription.getValue(it.id).size }
            if (plan.usesCrossSubscriptionGroup && allHidden) {
                blockEmptyGroup(CROSS_SUBSCRIPTION_GROUP)
            } else if (plan.usesCrossSubscriptionGroup) {
                requiredNodeGroups += CROSS_SUBSCRIPTION_GROUP
                appendLine("  - name: ${yamlString(CROSS_SUBSCRIPTION_GROUP)}")
                appendLine("    type: ${automaticGroupConfig.type}")
                appendLine("    use:")
                activeSubscriptions.filterNot(StoredSubscription::manualNode).forEach { subscription ->
                    appendLine("      - ${yamlString(mihomoProviderName(subscription.id))}")
                }
                val omissions = excluded.toMutableMap()
                if (networkPreferences.mergeDuplicates) {
                    val duplicates = NodeDuplicates.find(automaticSources.map { source ->
                        val rows = nodesBySubscription.getValue(source.id)
                        val omitted = excluded.getValue(source.id).toHashSet()
                        source.id to if (omitted.isEmpty()) rows else rows.filterNot { it["name"] in omitted }
                    })
                    for ((id, rows) in duplicates.groupBy(DuplicateNode::subscription)) {
                        omissions[id] = omissions.getValue(id) + rows.map(DuplicateNode::name)
                    }
                }
                excludeNames(omissions)
                appendLine("    url: $checkUrl")
                appendLine("    interval: ${automaticGroupConfig.intervalSeconds}")
                appendLine("    timeout: ${automaticGroupConfig.timeoutMs}")
                appendLine("    max-failed-times: ${automaticGroupConfig.maxFailedTimes}")
                appendLine("    expected-status: 204")
                automaticGroupConfig.tolerance?.let { appendLine("    tolerance: $it") }
                automaticGroupConfig.strategy?.let { appendLine("    strategy: $it") }
                appendLine("    lazy: true")
            }
            fixedTargets.forEach { target ->
                    requiredNodeGroups += fixedGroup(target)
                    val subscription = byId.getValue(requireNotNull(target.subscriptionId))
                    val node = nodesOf(subscription).getValue(requireNotNull(target.nodeId))
                    appendLine("  - name: ${yamlString(fixedGroup(target))}")
                    appendLine("    type: select")
                    appendLine("    use:")
                    appendLine("      - ${yamlString(mihomoProviderName(subscription.id))}")
                    appendLine(
                        "    filter: ${yamlString(exactRegex(mihomoNodePrefix(subscription.id) + node.name))}",
                    )
                }
            activeGroups.forEach { group ->
                if (group.members.isEmpty() && group.childGroups.isEmpty()) {
                    blockEmptyGroup(CustomProxyGroupValidator.groupName(group.id))
                    return@forEach
                }
                requiredNodeGroups += CustomProxyGroupValidator.groupName(group.id)
                val config = profile.tune(MihomoFeatureCompiler.automaticGroup(
                    when (group.strategy) {
                        CustomGroupStrategy.SELECT -> {
                            appendLine("  - name: ${yamlString(CustomProxyGroupValidator.groupName(group.id))}")
                            appendLine("    type: select")
                            appendLine("    proxies:")
                            group.members.forEach { appendLine("      - ${yamlString(fixedGroup(fixedMember(it)))}") }
                            group.childGroups.forEach { id ->
                                appendLine("      - ${yamlString(CustomProxyGroupValidator.groupName(id))}")
                            }
                            return@forEach
                        }
                        CustomGroupStrategy.LOWEST_LATENCY -> io.weave.client.domain.AutomaticStrategy.LOWEST_LATENCY
                        CustomGroupStrategy.FAILOVER -> io.weave.client.domain.AutomaticStrategy.FAILOVER
                        CustomGroupStrategy.LOAD_BALANCE -> io.weave.client.domain.AutomaticStrategy.LOAD_BALANCE
                    },
                ))
                if (group.entry != null) {
                    val candidates = group.entryCandidates
                    appendLine("  - name: ${yamlString(MihomoChain.entryGroup(group))}")
                    appendLine("    type: ${if (candidates.size > 1) "fallback" else "select"}")
                    appendLine("    proxies:")
                    candidates.indices.forEach { appendLine("      - ${yamlString(MihomoChain.entryAlias(group, it))}") }
                    if (candidates.size > 1) {
                        appendLine("    url: $checkUrl")
                        appendLine("    interval: 45")
                        appendLine("    timeout: 5000")
                        appendLine("    expected-status: 204")
                        appendLine("    lazy: true")
                    }
                }
                appendLine("  - name: ${yamlString(CustomProxyGroupValidator.groupName(group.id))}")
                appendLine("    type: ${config.type}")
                when {
                    group.childGroups.isNotEmpty() -> {
                        appendLine("    proxies:")
                        group.childGroups.forEach { id -> appendLine("      - ${yamlString(CustomProxyGroupValidator.groupName(id))}") }
                    }
                    group.entry != null -> {
                        appendLine("    use:")
                        appendLine("      - ${yamlString(chainProviderName(group))}")
                    }
                    else -> {
                        appendLine("    use:")
                        group.members.map { it.subscriptionId }.distinct().forEach { id ->
                            appendLine("      - ${yamlString(mihomoProviderName(id))}")
                        }
                        val names = group.members.map { ref ->
                            val subscription = byId.getValue(ref.subscriptionId)
                            exactBody(mihomoNodePrefix(subscription.id) + nodesOf(subscription).getValue(ref.nodeId).name)
                        }
                        appendLine("    filter: ${yamlString("^(?:" + names.joinToString("|") + ")$")}")
                    }
                }
                appendLine("    url: $checkUrl")
                appendLine("    interval: ${config.intervalSeconds}")
                appendLine("    timeout: ${config.timeoutMs}")
                appendLine("    max-failed-times: ${config.maxFailedTimes}")
                appendLine("    expected-status: 204")
                config.tolerance?.let { appendLine("    tolerance: $it") }
                config.strategy?.let { appendLine("    strategy: $it") }
                appendLine("    lazy: true")
            }
            appendLine("  - name: DEFAULT")
            appendLine("    type: select")
            appendLine("    proxies:")
            val requestedDefaultProxy = when (effectiveDefaultTarget?.kind) {
                RouteKind.AUTO -> if (
                    plan.usesCrossSubscriptionGroup
                ) {
                    CROSS_SUBSCRIPTION_GROUP
                } else {
                    autoGroup(requireNotNull(effectiveDefaultTarget.subscriptionId))
                }
                RouteKind.FIXED -> fixedGroup(effectiveDefaultTarget)
                RouteKind.GROUP -> CustomProxyGroupValidator.groupName(requireNotNull(effectiveDefaultTarget.groupId))
                RouteKind.DIRECT -> EXPLICIT_DIRECT_PROXY
                RouteKind.BLOCK, null -> null
            }
            val defaultProxies = DefaultProxyPolicy.compile(
                mode = mode,
                requestedProxy = requestedDefaultProxy,
                fallbackAutomaticProxy = if (
                    plan.usesCrossSubscriptionGroup
                ) {
                    CROSS_SUBSCRIPTION_GROUP.takeIf { activeSubscriptions.isNotEmpty() }
                } else {
                    activeSubscriptions.firstOrNull { !it.manualNode }?.let { autoGroup(it.id) }
                },
                directProxy = EXPLICIT_DIRECT_PROXY,
            )
            if (defaultProxies.isEmpty()) fail(RuntimeFailure.NO_SUBSCRIPTION)
            defaultProxies.forEach {
                appendLine("      - ${yamlString(it)}")
            }

            appendLine("rules:")
            val rules = when (mode) {
                RoutingMode.RULE -> routeCompiler.compileRules(
                    effectiveRoutes,
                    packageUids,
                    leadingRules + exceptionRules,
                    offlinePolicyRules + shareRules + override?.rules(overrideNames).orEmpty() + domainExceptions + localRules + following,
                    automaticGroupName = { subscriptionId ->
                        if (plan.usesCrossSubscriptionGroup) {
                            CROSS_SUBSCRIPTION_GROUP
                        } else {
                            autoGroup(subscriptionId)
                        }
                    },
                )
                RoutingMode.GLOBAL -> leadingRules + offlinePolicyRules + shareRules + "MATCH,DEFAULT"
                RoutingMode.DIRECT -> leadingRules + offlinePolicyRules + shareRules + "MATCH,$EXPLICIT_DIRECT_PROXY"
            }
            // The compiler appends a single MATCH after the trailing rules.
            if (localRules.isNotEmpty()) firstLocalRule = rules.size - 1 - following.size - localRules.size
            rules.forEach { appendLine("  - ${yamlString(it)}") }
        }

        AssembledMihomoConfig(
            override?.merge(yaml, overrideNames) ?: yaml, activeSubscriptions.mapTo(mutableSetOf()) { it.id }, requiredNodeGroups,
            PrivacyConfiguration.from(mode, networkPreferences, effectiveRoutes, effectiveDefaultTarget),
            shareGrants.mapTo(mutableSetOf()) { it.user }, grantReceipts,
            refusedNodes = subscriptions.filter { nodeScreen.hasRefused(it.id) }.flatMap { subscription ->
                val names = runtimeNodesOf(subscription.id).mapTo(hashSetOf()) { it["name"] }
                payloadParser.runtimeNodes(catalog.payload(subscription.id)).map { it["name"].toString() }.filterNot(names::contains)
            },
            overridden = override != null,
            processLookupOff = processLookupOff,
            firstLocalRule = firstLocalRule, localRuleIds = localDraft.filter { it.enabled }.map { it.id },
            localRevision = io.weave.client.routing.LocalRuleCompiler.revision(localDraft),
        )
    }

    /** The nodes that `mergeDuplicates` leaves out of the automatic selection across subscriptions. */
    internal fun duplicateNodes(): List<DuplicateNode> = secretStore.withRuntimeSnapshot { catalog ->
        NodeDuplicates.find(catalog.records().filter { it.hasPayload && !it.manualNode }
            .map { it.id to payloadParser.runtimeNodes(catalog.payload(it.id)) })
    }

    private fun validateTarget(
        owner: String,
        target: RouteTarget,
        subscriptions: Map<String, StoredSubscription>,
        groups: Map<String, CustomProxyGroup>,
        nodesOf: (StoredSubscription) -> Map<String, StoredNode>,
    ) {
        when (target.kind) {
            RouteKind.GROUP -> {
                val group = requireNotNull(groups[target.groupId]) { "$owner 指向的策略组已不存在，请重新选择" }
                group.nodeRefs.forEach { ref ->
                    val subscription = requireNotNull(subscriptions[ref.subscriptionId]) {
                        "$owner 使用的策略组包含已删除的订阅"
                    }
                    require(ref.nodeId in nodesOf(subscription)) {
                        "$owner 使用的策略组包含已失效的节点"
                    }
                }
            }
            RouteKind.DIRECT, RouteKind.BLOCK -> Unit
            RouteKind.AUTO -> {
                val id = requireNotNull(target.subscriptionId) {
                    "$owner 没有指定订阅"
                }
                require(subscriptions[id]?.manualNode == false) {
                    "$owner 指向的订阅不可用于 Mihomo；当前仅支持 Clash YAML"
                }
            }
            RouteKind.FIXED -> {
                val id = requireNotNull(target.subscriptionId) {
                    "$owner 没有指定订阅"
                }
                val nodeId = requireNotNull(target.nodeId) {
                    "$owner 没有指定节点"
                }
                val subscription = requireNotNull(subscriptions[id]) {
                    "$owner 指向的订阅不可用于 Mihomo；当前仅支持 Clash YAML"
                }
                require(nodeId in nodesOf(subscription)) {
                    "$owner 指向的节点已不存在，请重新选择"
                }
            }
        }
    }

    private fun autoGroup(subscriptionId: String) = "sub.$subscriptionId.auto"

    private fun fixedGroup(target: RouteTarget): String =
        "node.${target.subscriptionId}.${target.nodeId}"

    private fun exactRegex(value: String): String = "^" + exactBody(value) + "$"

    private fun exactBody(value: String): String = buildString {
        value.forEach { character ->
            if (character in REGEX_META_CHARACTERS) append('\\')
            append(character)
        }
    }

    private fun chainProviderName(group: CustomProxyGroup) = "chain_${group.id.filter(Char::isLetterOrDigit)}"

    private fun yamlString(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when {
                char == '"' || char == '\\' -> { append('\\'); append(char) }
                char.code < 0x20 || char.code == 0x85 || char.code == 0x2028 || char.code == 0x2029 ->
                    append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
        append('"')
    }

    companion object {
        /** Local HTTP/SOCKS port for the optional system proxy and LAN sharing. */
        const val MIXED_PORT = 7890
        private const val EXPLICIT_DIRECT_PROXY = "WEAVE-DIRECT"
        /** The name that the core gives the listeners of the phone's own hotspot. */
        private const val HOTSPOT_INBOUND = "IN-NAME,weave-hotspot"
        private const val CROSS_SUBSCRIPTION_GROUP = "WEAVE-CROSS-AUTO"
        internal const val HEALTH_CHECK_URL = "http://www.gstatic.com/generate_204"
        private const val REGEX_META_CHARACTERS = "\\.^$|?*+()[]{}"
    }
}

/**
 * Builds the DEFAULT group without silently falling back to a direct connection.
 *
 * Direct access remains available when the user explicitly selects it. In every proxy mode a
 * missing or failed target stays failed closed instead of exposing the device's physical IP.
 */
internal object DefaultProxyPolicy {
    fun compile(
        mode: RoutingMode,
        requestedProxy: String?,
        fallbackAutomaticProxy: String?,
        directProxy: String,
    ): List<String> = listOfNotNull(
        requestedProxy ?: when (mode) {
            RoutingMode.DIRECT -> directProxy
            RoutingMode.RULE, RoutingMode.GLOBAL -> fallbackAutomaticProxy
        },
    )
}
