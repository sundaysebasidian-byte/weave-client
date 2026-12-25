package io.weave.client.ui

import io.weave.client.data.HotspotStore
import io.weave.client.data.LanShareGrantStore
import io.weave.client.routing.NodeRef
import io.weave.client.routing.ServiceExitStore
import io.weave.client.subscription.NodeDetails
import io.weave.client.subscription.NodeShareLink
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.routing.ServiceCategory
import io.weave.client.routing.ServiceCatalogStore
import io.weave.client.routing.LocalRouteRuleStore
import io.weave.client.core.engine.MihomoConfigAssembler
import io.weave.client.core.engine.ConfigOverrideStore
import android.app.Application
import io.weave.client.R
import io.weave.client.routing.ClashOverlayStore
import io.weave.client.routing.ClashRouteOverlay
import io.weave.client.transfer.DavAction
import io.weave.client.transfer.DavConflict
import io.weave.client.transfer.DavFolder
import io.weave.client.transfer.WeaveBackup
import io.weave.client.transfer.WebDavSnapshots
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.Immutable
import io.weave.client.WeaveLocales
import io.weave.client.apps.InstalledApp
import io.weave.client.apps.InstalledAppRepository
import io.weave.client.data.AppRouteStore
import io.weave.client.data.RecoveryVault
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.data.fixedRef
import io.weave.client.data.RoutingPreset
import io.weave.client.data.quickRoutingPreset
import io.weave.client.data.RoutingPresetSlot
import io.weave.client.data.RoutingPresetSnapshot
import io.weave.client.data.ProfileStorage
import io.weave.client.data.StaleProfileEditor
import io.weave.client.core.diagnostics.PrivacyConfiguration
import io.weave.client.core.diagnostics.PrivacyObservationReport
import io.weave.client.core.diagnostics.PrivacyObservatory
import io.weave.client.core.diagnostics.CommonEndpointProbe
import io.weave.client.core.diagnostics.CommonEndpointReport
import io.weave.client.core.dns.DnsProbeResult
import io.weave.client.core.dns.DnsProviderProbe
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.core.ipquality.IpQualityProbe
import io.weave.client.core.ipquality.IpQualityReport
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.core.vpn.appliedTunIpMode
import io.weave.client.core.vpn.isCurrentTun
import io.weave.client.domain.AppRoute
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsRoutingMode
import io.weave.client.domain.DnsTransport
import io.weave.client.domain.EditableSubscription
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.hasLiveSubscriptionExit
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StartupCheck
import io.weave.client.domain.StrategyScope
import io.weave.client.domain.Subscription
import io.weave.client.subscription.convert.OpenVpnAccount
import io.weave.client.subscription.convert.OpenVpnCredentialsNeeded
import io.weave.client.domain.WeavePalette
import io.weave.client.domain.WeaveLanguage
import io.weave.client.subscription.SubscriptionRepository
import io.weave.client.subscription.UNNAMED_SUBSCRIPTION
import io.weave.client.subscription.subscriptionNameOr
import io.weave.client.subscription.SubscriptionGuardException
import io.weave.client.subscription.SubscriptionUpdate
import io.weave.client.subscription.withValidatedStartupSubscriptionIndexes
import io.weave.client.subscription.QrCodeImageReader
import io.weave.client.transfer.LanTransferClient
import io.weave.client.transfer.LanTransferCodec
import io.weave.client.transfer.LanTransferLink
import io.weave.client.transfer.OneTimeLanTransferServer
import io.weave.client.policy.PolicyPack
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.CustomProxyGroupValidator
import io.weave.client.routing.GroupProfileStore
import io.weave.client.routing.LocalRouteRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineStart
import io.weave.client.core.quality.AndroidProbeHistory
import io.weave.client.core.quality.ThroughputSamples
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Work handed to the UI by shortcuts, the Quick Settings tile, deep links or the share sheet. */
sealed interface ExternalRequest {
    data object Connect : ExternalRequest
    data object Disconnect : ExternalRequest
    data object OpenImport : ExternalRequest
    data object ChooseExit : ExternalRequest
    data class Launcher(val id: String) : ExternalRequest
    data class Import(val value: io.weave.client.subscription.ExternalImport) : ExternalRequest
}

/** A readiness wait must not consume or dispatch a newer launcher/share request. */
internal suspend fun claimExternalRequest(
    pending: MutableStateFlow<ExternalRequest?>,
    request: ExternalRequest,
    mayClaim: () -> Boolean = { true },
    awaitReady: suspend () -> Unit,
): Boolean {
    if (request == ExternalRequest.Connect || request == ExternalRequest.Disconnect || request == ExternalRequest.ChooseExit || request is ExternalRequest.Launcher) {
        awaitReady()
    }
    currentCoroutineContext().ensureActive()
    return mayClaim() && pending.compareAndSet(request, null)
}

@Immutable
data class RuleSetState(
    val sets: List<io.weave.client.routing.RemoteRuleSet> = emptyList(),
    val running: Boolean = false,
    val error: String? = null,
)

@Immutable
data class BackupState(
    val running: Boolean = false,
    val preview: io.weave.client.transfer.BackupPreview? = null,
    val versions: List<String>? = null,
    val error: String? = null,
    val message: String? = null,
)

@Immutable
data class SubscriptionImportState(
    val running: Boolean = false,
    val error: String? = null,
    val completedId: String? = null,
    val externalPreviewId: String? = null,
    /** The OpenVPN profile is complete except for the account it signs in with. */
    val needsAccount: Boolean = false,
)

@Immutable
data class ClientImportState(
    val running: Boolean = false,
    val preview: io.weave.client.subscription.MigrationPreview? = null,
    val error: String? = null,
    val completed: Subscription? = null,
    val catalogue: io.weave.client.subscription.ClientSourceCatalogue? = null,
    val batchPreview: io.weave.client.subscription.MigrationBatchPreview? = null,
    val completedSubscriptions: List<Subscription> = emptyList(),
)

@Immutable
data class SubscriptionEditorState(
    val subscriptionId: String? = null,
    val loading: Boolean = false,
    val editor: EditableSubscription? = null,
    val running: Boolean = false,
    val error: String? = null,
    val revision: Long = 0,
    val audit: io.weave.client.subscription.SubscriptionAudit? = null,
)

@Immutable
data class LanTransferState(
    val running: Boolean = false,
    val exportLink: String = "",
    val error: String? = null,
    val message: String? = null,
    val confirmationCode: String = "",
    val pendingLink: String = "",
    val sharedNames: List<String> = emptyList(),
    val pendingLinkRevision: Long = 0L,
    val imported: Boolean = false,
) {
    override fun toString(): String = "LanTransferState(running=$running, imported=$imported)"
}

@Immutable
data class PolicyPackState(
    val packs: List<PolicyPack> = emptyList(),
    val running: Boolean = false,
    val error: String? = null,
    val message: String? = null,
)

@Immutable
data class SubscriptionHealthState(
    val subscriptionId: String? = null,
    val running: Boolean = false,
    val nodes: List<NodeHealthSnapshot> = emptyList(),
    val error: String? = null,
    val checkedAtMillis: Long? = null,
)

@Immutable
data class LocalRouteRuleState(
    val rules: List<LocalRouteRule> = emptyList(),
    val error: String? = null,
)

@Immutable
data class IpQualityProbeState(
    val running: Boolean = false,
    val report: IpQualityReport? = null,
    val error: String? = null,
    val stale: Boolean = false,
) {
    fun stopped() = copy(running = false, stale = stale || (running && report != null))
}

@Immutable
data class CommonEndpointProbeState(
    val running: Boolean = false,
    val report: CommonEndpointReport? = null,
    val error: String? = null,
    val stale: Boolean = false,
    val progress: List<io.weave.client.core.diagnostics.CommonEndpointResult> = emptyList(),
) {
    fun stopped() = copy(running = false, progress = emptyList(), stale = stale || (running && report != null))
}

@Immutable
internal data class LeakProbeState(
    val running: Boolean = false,
    val report: io.weave.client.core.diagnostics.LeakReport? = null,
    val stale: Boolean = false,
    val unavailable: Boolean = false,
) {
    fun stopped() = copy(running = false, stale = stale || (running && report != null))
}

@Immutable
data class DnsProbeState(
    val running: Boolean = false,
    val results: Map<DnsProfile, DnsProbeResult> = emptyMap(),
    val error: String? = null,
    val completedAtMs: Long? = null,
)

@Immutable
data class DownloadProbeState(
    val running: Boolean = false,
    val measurement: io.weave.client.core.diagnostics.DownloadMeasurement? = null,
    val error: String? = null,
)

internal data class StartupProfile(
    val routes: List<AppRoute>,
    val settings: io.weave.client.data.UiSettingsSnapshot,
    val recovery: io.weave.client.data.RecoveryState,
) {
    companion object {
        fun read(application: Application): StartupProfile = io.weave.client.data.ProfileStorage.access(application) {
            StartupProfile(
                routes = AppRouteStore(application).load(),
                settings = RuntimeSettingsStore(application).uiSnapshot(),
                recovery = RecoveryVault(application).snapshot(),
            )
        }
    }
}

class AppViewModel internal constructor(
    application: Application,
    initialProfile: StartupProfile,
    createRepository: () -> SubscriptionRepository = { SubscriptionRepository(application) },
) : AndroidViewModel(application) {
    private val appUpdateOwner = lazy { io.weave.client.ui.update.NextUpdateController(application, viewModelScope) }
    internal val appUpdates by appUpdateOwner
    private val subscriptionRepository by lazy(createRepository)
    private val installedAppRepository = InstalledAppRepository(application)
    private val routeStore = AppRouteStore(application)
    private val settingsStore = RuntimeSettingsStore(application)
    private val recoveryVault = RecoveryVault(application)
    private val groupProfile by lazy { GroupProfileStore(application, subscriptionRepository, routes = routeStore, settings = settingsStore) }
    // Serialize the foreground application's disk writes and state publication; ProfileStorage
    // owns the real cross-process lock and rejects older owners under the transaction.
    private val profileOwner = Mutex()
    private var routingSave: Job? = null
    private var routingWrite = 0L
    private var routingReloadMessage: String? = null
    private val mutableGroupProfileEpoch = MutableStateFlow<String?>(null)
    internal val groupProfileEpoch = mutableGroupProfileEpoch.asStateFlow()
    private val profileEpoch get() = mutableGroupProfileEpoch.value
    private val backup by lazy { io.weave.client.transfer.WeaveBackup(application, subscriptionRepository) }
    private val dnsProviderProbe by lazy { DnsProviderProbe(getApplication()) }
    private val qrCodeImageReader = QrCodeImageReader(application)
    private val lanTransferServer = OneTimeLanTransferServer()

    private val mutableDashboard = MutableStateFlow(
        DashboardState(
            routingMode = initialProfile.settings.routing.mode,
            defaultRouteTarget = initialProfile.settings.routing.defaultTarget,
            startupCheck = StartupCheck.PENDING,
        ),
    )
    val dashboard = mutableDashboard.asStateFlow()

    private val mutableRoutes = MutableStateFlow<List<AppRoute>>(
        initialProfile.routes,
    )
    val routes = mutableRoutes.asStateFlow()

    private val mutableNetworkPreferences = MutableStateFlow(initialProfile.settings.routing.network)
    val networkPreferences = mutableNetworkPreferences.asStateFlow()
    val weavePalette = mutableNetworkPreferences
        .map { it.weavePalette }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, initialProfile.settings.routing.network.weavePalette)

    private val mutableLanguage = MutableStateFlow(
        initialProfile.settings.explicitLanguage
            ?: WeaveLocales.builtInSystemLanguage(WeaveLocales.systemLocales(application)),
    )
    val language = mutableLanguage.asStateFlow()
    private val mutableLanguageFollowsSystem = MutableStateFlow(initialProfile.settings.explicitLanguage == null)
    val languageFollowsSystem = mutableLanguageFollowsSystem.asStateFlow()

    private val mutableExternalRequest = MutableStateFlow<ExternalRequest?>(null)
    val externalRequest = mutableExternalRequest.asStateFlow()

    fun offerExternalRequest(request: ExternalRequest) {
        mutableExternalRequest.value = request
    }

    suspend fun claimExternalRequest(request: ExternalRequest, mayClaim: () -> Boolean): Boolean =
        claimExternalRequest(mutableExternalRequest, request, mayClaim, ::awaitReady)

    /** Runs only after the user confirmed the source shown in the external-import dialog. */
    fun importExternal(value: io.weave.client.subscription.ExternalImport, name: String, externalPreviewId: String) {
        runSubscriptionImport(externalPreviewId) {
            when (value) {
                is io.weave.client.subscription.ExternalImport.Remote -> subscriptionRepository.importText(name, value.url)
                is io.weave.client.subscription.ExternalImport.Inline -> subscriptionRepository.importText(name, value.text)
                is io.weave.client.subscription.ExternalImport.Document -> subscriptionRepository.importFile(name, Uri.parse(value.uri))
            }
        }
    }

    private val mutableInstalledApps = MutableStateFlow<List<InstalledApp>>(emptyList())
    val installedApps = mutableInstalledApps.asStateFlow()
    private val mutableInstalledAppsStatus = MutableStateFlow(InstalledAppsStatus.IDLE)
    internal val installedAppsStatus = mutableInstalledAppsStatus.asStateFlow()

    private val mutableSubscriptions = MutableStateFlow<List<Subscription>>(emptyList())
    val subscriptions = mutableSubscriptions.asStateFlow()

    private val mutableNodes = MutableStateFlow<List<ProxyNode>>(emptyList())
    val nodes = mutableNodes.asStateFlow()

    private val mutableImportState = MutableStateFlow(SubscriptionImportState())
    val importState = mutableImportState.asStateFlow()
    internal val importDraft = SubscriptionImportDraft()
    private val mutableClientImportState = MutableStateFlow(ClientImportState())
    val clientImportState = mutableClientImportState.asStateFlow()

    private var subscriptionEditorEpoch: String? = null
    private var subscriptionEditorRead = 0L
    private var subscriptionPreviewJob: Job? = null
    private val mutableEditorState = MutableStateFlow(SubscriptionEditorState())
    val editorState = mutableEditorState.asStateFlow()
    private val mutableUpdatePreview = MutableStateFlow<io.weave.client.subscription.SubscriptionUpdatePreview?>(null)
    val updatePreview = mutableUpdatePreview.asStateFlow()

    fun discardUpdatePreview() {
        val preview = mutableUpdatePreview.value ?: return
        mutableUpdatePreview.value = null
        subscriptionRepository.discardReview(preview.token)
    }

    fun confirmUpdatePreview(acceptCountChange: Boolean) {
        val preview = mutableUpdatePreview.value ?: return
        val editor = mutableEditorState.value
        if (editor.running || editor.subscriptionId != preview.subscriptionId || !preview.audit.canApply(acceptCountChange)) return
        mutableUpdatePreview.value = null
        runSubscriptionMutation(preview.subscriptionId, { "订阅已安全更新" }) {
            subscriptionRepository.applyReview(preview.token, acceptCountChange)
        }
    }

    private fun prepareUpdatePreview(id: String, onComplete: (Boolean) -> Unit = {},
        prepare: suspend () -> io.weave.client.subscription.SubscriptionUpdatePreview) {
        val current = mutableEditorState.value
        if (current.running || current.subscriptionId != id) return
        val active = current.copy(running = true, error = null)
        mutableEditorState.value = active
        subscriptionPreviewJob = viewModelScope.launch {
            var offered = false
            var error: String? = null
            try {
                probeSafely { prepare() }.onSuccess { preview ->
                    if (mutableEditorState.value === active) {
                        mutableUpdatePreview.value = preview
                        offered = true
                        val token = preview.token
                        viewModelScope.launch {
                            delay(300_000)
                            if (mutableUpdatePreview.value?.token == token) discardUpdatePreview()
                        }
                    } else subscriptionRepository.discardReview(preview.token)
                }.onFailure { error = it.message ?: "订阅修改失败" }
            } finally {
                if (mutableEditorState.value === active) {
                    mutableEditorState.value = active.copy(running = false, error = error)
                    onComplete(offered)
                }
            }
        }
    }

    private val mutableLanTransferState = MutableStateFlow(LanTransferState())
    private var lanExportJob: Job? = null
    private var lanExportRevision = 0L
    private var lanScanRevision = 0L
    val lanTransferState = mutableLanTransferState.asStateFlow()


    private val mutableSubscriptionHealth = MutableStateFlow(SubscriptionHealthState())
    val subscriptionHealth = mutableSubscriptionHealth.asStateFlow()


    private val mutableSubscriptionRefreshState = MutableStateFlow(SubscriptionRefreshState())
    val subscriptionRefreshState = mutableSubscriptionRefreshState.asStateFlow()

    private val mutablePrivacyDns = MutableStateFlow(PrivacyDnsState())
    internal val privacyDns = mutablePrivacyDns.asStateFlow()
    private val mutableLeaks = MutableStateFlow(LeakProbeState())
    internal val leaks = mutableLeaks.asStateFlow()

    private val mutableIpQualityState = MutableStateFlow(IpQualityProbeState())
    val ipQualityState = mutableIpQualityState.asStateFlow()

    private val mutableCommonEndpointState = MutableStateFlow(CommonEndpointProbeState())
    val commonEndpointState = mutableCommonEndpointState.asStateFlow()
    private var linkCheckJob: Job? = null
    private val mutableLinkCheck = MutableStateFlow<LinkCheck?>(null)
    /** The last measurement of the current path; gone as soon as the path or the exit changes. */
    internal val linkCheck = mutableLinkCheck.asStateFlow()

    private val mutableDnsProbeState = MutableStateFlow(DnsProbeState())
    val dnsProbeState = mutableDnsProbeState.asStateFlow()

    private val recoveryCenter = RecoveryCenterOwner(
        scope = viewModelScope,
        initial = initialProfile.recovery,
        read = { withContext(Dispatchers.IO) { recoveryVault.snapshot() } },
        clear = { withContext(Dispatchers.IO) { WeaveVpnService.clearRecoverySafeMode(getApplication()) } },
        onClearCompleted = { verified ->
            val message = if (verified) "安全模式已解除，可以重新连接" else "请求失败"
            mutableDashboard.update { it.copy(statusMessage = message) }
        },
    )
    internal val recoveryState = recoveryCenter.state
    // The UI lifecycle explicitly enables this while the home screen is resumed. Starting
    // disabled prevents a connected service from being polled during ViewModel construction.
    private val mutableDashboardVisible = MutableStateFlow(false)
    private val mutableDashboardScrolling = MutableStateFlow(false)
    private val installedAppsRefresh = InstalledAppsRefresh(
        scope = viewModelScope,
        read = { withContext(Dispatchers.IO) { installedAppRepository.listLaunchableApps() } },
        publish = { mutableInstalledApps.value = it },
        publishStatus = { mutableInstalledAppsStatus.value = it },
    )
    private var installedAppsReleaseJob: Job? = null
    private var privacyProbeJob: Job? = null
    private val dnsProbePermits = Semaphore(3)
    private var dnsProbeJob: Job? = null
    private var dnsGeneration = 0L
    private var downloadProbeJob: Job? = null
    private val mutableDownloadState = MutableStateFlow(DownloadProbeState())
    val downloadState = mutableDownloadState.asStateFlow()
    private var subscriptionHealthJob: Job? = null
    // Main-owned. Snapshot reads have lower priority than an explicit health check.
    private var passiveHealthReadGeneration = 0L
    private var routeHealthSelection: Pair<Any, String>? = null
    private var activeHealthSubscriptionId: String? = null
    private var subscriptionsLoaded = false
    private val healthCache = object : LinkedHashMap<String, SubscriptionHealthState>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SubscriptionHealthState>?) = size > 8
    }
    private val mutableFavoriteNodes = MutableStateFlow(initialProfile.settings.favorites)
    val favoriteNodes = mutableFavoriteNodes.asStateFlow()
    private val startupJob: Job
    private val readiness = kotlinx.coroutines.CompletableDeferred<Unit>()

    /**
     * Local data is loaded and the `:vpn` state mirror has synced (or timed out), so a request
     * from a shortcut or tile sees the real connection state instead of the defaults.
     */
    /** Read only after awaitReady: failed reads must not look like a fresh installation. */
    fun hasLoadedLocalSubscriptions(): Boolean = subscriptionsLoaded

    suspend fun awaitReady() {
        readiness.await()
        awaitRoutingSave()
        CoreClient.awaitConnectedIfAttached()
    }

    internal suspend fun awaitRoutingSave() {
        var pending = routingSave
        while (pending != null) {
            pending.join()
            if (pending === routingSave) return
            pending = routingSave
        }
    }

    private val mutableTrafficHistory = MutableStateFlow<List<Long>>(emptyList())
    /** Recent download-rate samples for the dashboard sparkline; in memory only. */
    val trafficHistory = mutableTrafficHistory.asStateFlow()
    private val mutableCustomGroups = MutableStateFlow<List<io.weave.client.routing.CustomProxyGroup>>(emptyList())
    val customGroups = mutableCustomGroups.asStateFlow()

    private var subscriptionScheduleSync = 0L

    internal val launcherExits = LauncherExits(application)

    init {
        viewModelScope.launch {
            awaitReady()
            if (hasLoadedLocalSubscriptions()) launcherExits.observe(nodes, favoriteNodes, subscriptions)
            else launcherExits.published.value = emptyList()
        }
        viewModelScope.launch {
            io.weave.client.core.ipc.AutomationAccess.revisions.collect { revision ->
                if (revision > 0) {
                    awaitReady()
                    profileOwner.withLock {
                        withContext(Dispatchers.IO) { probeSafely { groupProfile.read() } }.onSuccess(::publishGroupProfile)
                    }
                }
            }
        }
        // The store constructor can repair encrypted indexes. Never do that on the UI thread,
        // and never sanitize references against an empty, still-loading node list.
        startupJob = viewModelScope.launch {
            profileOwner.withLock {
                // Check the APK in the same IO pass so a slow first composition cannot
                // strand the connection controls between two main-thread dispatches.
                val (loaded, coreAvailable) = withContext(Dispatchers.IO) {
                    val profile = probeSafely { withValidatedStartupSubscriptionIndexes { groupProfile.read() } }
                    profile to (profile.isSuccess && io.weave.client.core.bridge.NativeBridge.isInstalled(application))
                }
                loaded.onSuccess {
                    publishGroupProfile(it)
                    subscriptionsLoaded = true
                }.onFailure {
                    mutableDashboard.update { it.copy(statusMessage = "订阅读取失败，请重新打开应用") }
                }
                mutableDashboard.update { it.finishStartupCheck(subscriptionsLoaded, coreAvailable) }
            }
            readiness.complete(Unit)
        }
        viewModelScope.launch { syncSubscriptionSchedule() }
        viewModelScope.launch {
            var previousRevision = VpnRuntimeState.snapshot.value.revision
            var previousState = VpnRuntimeState.snapshot.value.state
            var previousMessage = VpnRuntimeState.snapshot.value.message
            var previouslyAcceptedEvidence = VpnRuntimeState.snapshot.value.isCurrentTun(previousRevision)
            VpnRuntimeState.snapshot.collect { runtime ->
                val changed = runtime.revision != previousRevision || runtime.state != previousState
                val acceptsEvidence = runtime.isCurrentTun(runtime.revision)
                if (changed || (previouslyAcceptedEvidence && !acceptsEvidence)) invalidateDiagnostics()
                previouslyAcceptedEvidence = acceptsEvidence
                if (changed) {
                    passiveHealthReadGeneration++
                    subscriptionHealthJob?.cancel()
                    subscriptionHealthJob = null
                    activeHealthSubscriptionId = null
                    healthCache.clear()
                    mutableSubscriptionHealth.update { previous ->
                        SubscriptionHealthState(subscriptionId = previous.subscriptionId,
                            error = if (previous.checkedAtMillis != null || previous.running) "网络已变化，请重新测速" else previous.error)
                    }
                }
                previousRevision = runtime.revision
                previousState = runtime.state
                // Every snapshot carries the last message, including path-only updates and the
                // replay sent when the UI rebinds; announce it only when it is actually new.
                val newMessage = runtime.message?.takeIf { !runtime.replayed && it != previousMessage }
                previousMessage = runtime.message
                mutableDashboard.update {
                    it.copy(
                        connectionState = runtime.state,
                        networkPathStatus = runtime.pathStatus,
                        retainedConfiguration = runtime.retainedConfiguration,
                        connectedSince = runtime.connectedSince,
                        connectionFailure = runtime.message.takeIf { runtime.state == ConnectionState.ERROR },
                        statusMessage = newMessage ?: it.statusMessage,
                    )
                }
                if (changed || newMessage != null) refreshRecoveryState()
                if (changed && runtime.state == ConnectionState.CONNECTED) {
                    profileOwner.withLock {
                        val live = withContext(Dispatchers.IO) { probeSafely { settingsStore.defaultRouteTarget() } }
                        val shown = mutableDashboard.value.defaultRouteTarget
                        if (live.isSuccess && live.getOrNull().fixedRef() != shown.fixedRef()) {
                            withContext(Dispatchers.IO) { probeSafely { groupProfile.read() } }.onSuccess(::publishGroupProfile)
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            var previousRevision: Long? = null
            combine(
                VpnRuntimeState.snapshot,
                mutableDashboardVisible,
                mutableDashboardScrolling,
            ) { runtime, visible, scrolling ->
                runtime.dashboardTrafficRevision() to (visible && !scrolling)
            }.distinctUntilChanged().collectLatest { (revision, visible) ->
                if (revision != previousRevision) {
                    previousRevision = revision
                    mutableTrafficHistory.value = emptyList()
                    mutableDashboard.update {
                        it.copy(
                            activeNode = null,
                            uploadBytesPerSecond = 0,
                            downloadBytesPerSecond = 0,
                            attributedAppConnections = 0,
                            sessionTraffic = null,
                            fallbackToken = null,
                            exitSignal = io.weave.client.core.control.ExitSignal.FINE,
                        )
                    }
                }
                if (revision == null || !visible) return@collectLatest
                // A fling can briefly report idle between gestures. collectLatest cancels
                // this settling window if scrolling/covering/backgrounding resumes.
                delay(DashboardRefreshPolicy.RESUME_SETTLE_MS)
                val refreshPolicy = DashboardRefreshPolicy()
                while (isActive) {
                    val runtime = withContext(Dispatchers.IO) {
                        CoreClient.queryRuntime()
                    }
                    if (VpnRuntimeState.snapshot.value.dashboardTrafficRevision() != revision ||
                        !mutableDashboardVisible.value || mutableDashboardScrolling.value
                    ) return@collectLatest
                    if (runtime != null) {
                        val previousActiveNode = mutableDashboard.value.activeNode?.name
                        val previousSignal = mutableDashboard.value.exitSignal
                        mutableDashboard.update { it.withRuntime(runtime) }
                        mutableLinkCheck.update { it?.after(previousSignal, runtime) }
                        val currentActiveNode = mutableDashboard.value.activeNode?.name
                        // Automatic proxy-group failover can change the live exit without
                        // restarting the TUN revision; mark earlier diagnostics historical.
                        if (previousActiveNode != null && currentActiveNode != null && previousActiveNode != currentActiveNode) {
                            invalidateDiagnostics()
                        }
                        mutableTrafficHistory.update { history ->
                            appendTrafficHistorySample(history, runtime.downloadBytesPerSecond, TRAFFIC_HISTORY_SAMPLES)
                        }
                    }
                    delay(refreshPolicy.nextDelayMillis(runtime))
                }
            }
        }
    }

    fun setDashboardVisible(visible: Boolean) {
        mutableDashboardVisible.value = visible
    }

    fun setDashboardScrolling(scrolling: Boolean) {
        mutableDashboardScrolling.value = scrolling
    }

    fun toggleFavoriteNode(node: ProxyNode) {
        val key = "${node.subscriptionId}/${node.id}"
        val epoch = profileEpoch ?: return
        viewModelScope.launch {
            profileOwner.withLock {
                val current = mutableFavoriteNodes.value
                if (key !in current && current.size >= io.weave.client.data.MAX_FAVORITE_NODES) {
                    mutableDashboard.update { it.copy(statusMessage = "收藏已达到上限") }
                    return@withLock
                }
                val next = if (key in current) current - key else current + key
                probeSafely {
                    withContext(Dispatchers.IO) {
                        io.weave.client.data.ProfileStorage.withCurrentEpoch(getApplication(), epoch) {
                            settingsStore.setFavoriteNodeIds(next)
                        }
                    }
                }.onSuccess { mutableFavoriteNodes.value = next }
                    .onFailure { mutableDashboard.update { it.copy(statusMessage = "无法保存收藏") } }
            }
        }
    }

    fun ensureInstalledAppsLoaded(forceRefresh: Boolean = false) {
        installedAppsReleaseJob?.cancel()
        installedAppsRefresh.ensure(forceRefresh)
    }

    fun releaseInstalledAppsWhenIdle() {
        installedAppsReleaseJob?.cancel()
        installedAppsReleaseJob = viewModelScope.launch {
            delay(INSTALLED_APP_CACHE_IDLE_MS)
            installedAppsRefresh.release()
        }
    }

    fun connect() {
        mutableDashboard.update {
            it.copy(
                statusMessage = when (it.startupCheck) {
                    StartupCheck.PENDING -> "正在载入本地订阅"
                    StartupCheck.SUBSCRIPTIONS_FAILED -> "订阅读取失败，请重新打开应用"
                    StartupCheck.COMPLETE -> if (it.coreAvailable) "正在申请 VPN 权限"
                        else "Mihomo 原生库未能加载，已拒绝建立 VPN"
                },
            )
        }
    }

    fun selectMode(mode: RoutingMode) {
        saveRouting(mode, null, "正在安全应用新的运行模式")
    }

    fun dismissMessage() {
        mutableDashboard.update { it.copy(statusMessage = null) }
    }

    internal fun dismissDisplayedMessage(displayed: String) {
        mutableDashboard.clearDisplayedStatus(displayed)
    }

    fun privacyReport(
        runtime: VpnRuntimeSnapshot = VpnRuntimeState.snapshot.value,
        lockdown: Boolean? = CoreClient.lockdownEnabled,
    ): PrivacyObservationReport = PrivacyObservatory.inspectSession(runtime, lockdown) {
        val saved = mutableDashboard.value
        PrivacyConfiguration.from(
            saved.routingMode, mutableNetworkPreferences.value, mutableRoutes.value, saved.defaultRouteTarget,
        )
    }

    fun refreshRecoveryState() = recoveryCenter.refresh()

    fun clearRecoverySafeMode() = recoveryCenter.clearSafeMode()

    fun setRouteTarget(epoch: String, packageName: String, target: RouteTarget, onComplete: (Result<Unit>) -> Unit) =
        changeAppRoutes(epoch, "正在安全应用新的应用分流", onComplete) { profile ->
            if (profile.routes.none { it.packageName == packageName } ||
                !target.hasLiveSubscriptionExit(profile.subscriptions, profile.nodes, profile.groups)
            ) throw StaleProfileEditor()
            profile.routes.map { if (it.packageName == packageName) it.copy(target = target) else it }
        }

    fun removeAppRoute(epoch: String, packageName: String, onComplete: (Result<Unit>) -> Unit) =
        changeAppRoutes(epoch, "正在安全应用新的应用分流", onComplete) { profile ->
            profile.routes.filterNot { it.packageName == packageName }
        }

    fun setDefaultRouteTarget(epoch: String, target: RouteTarget, onComplete: (Result<Unit>) -> Unit) =
        applyRouteChange("正在安全切换默认出口", onComplete) { groupProfile.changeDefault(epoch, target) }

    fun setAutomaticStrategy(strategy: AutomaticStrategy) = saveNetworkPreferences(
        "正在应用新的自动节点策略", { it.copy(automaticStrategy = strategy) },
        { settingsStore.setAutomaticStrategy(strategy) },
    )

    fun setStrategyScope(scope: StrategyScope) = saveNetworkPreferences(
        "正在应用新的订阅策略组范围", { it.copy(strategyScope = scope) },
        { settingsStore.setStrategyScope(scope) },
    )

    fun setDnsTransport(transport: DnsTransport) = saveNetworkPreferences(
        if (mutableNetworkPreferences.value.dnsProfile == DnsProfile.CUSTOM) null else "正在安全切换加密 DNS",
        { it.copy(dnsTransport = transport) },
        { settingsStore.setDnsTransport(transport) },
    )

    fun setDnsProfile(profile: DnsProfile) = saveNetworkPreferences(
        "正在应用 DNS 过滤策略", { it.copy(dnsProfile = profile) },
        { settingsStore.setDnsProfile(profile) },
    )

    fun setDnsRoutingMode(mode: DnsRoutingMode) = saveNetworkPreferences(
        "正在应用 DNS 分流策略", { it.copy(dnsRoutingMode = mode) },
        { settingsStore.setDnsRoutingMode(mode) },
    )

    fun probeDnsProviders() {
        if (dnsProbeJob?.isActive == true) return
        val generation = ++dnsGeneration
        val preferences = mutableNetworkPreferences.value
        mutableDnsProbeState.value = DnsProbeState(running = true)
        dnsProbeJob = viewModelScope.launch {
            val probeSession = dnsProviderProbe.session(this, preferences)
            val profiles = DnsProfile.entries.filter { it != DnsProfile.CUSTOM || preferences.customDnsEndpoint.isNotBlank() }
            var failures = 0
            publishDnsProbeResults(
                profiles,
                dnsProbePermits,
                probe = { profile -> probeSafely { probeSession.probe(profile) } },
                publish = { profile, result ->
                    if (generation == dnsGeneration) {
                        result.onSuccess { probeResult ->
                            mutableDnsProbeState.update { state ->
                                state.copy(results = state.results + (profile to probeResult))
                            }
                        }.onFailure { failures++ }
                    }
                },
            )
            if (generation == dnsGeneration) mutableDnsProbeState.update {
                it.copy(running = false, completedAtMs = System.currentTimeMillis(), error = if (failures == profiles.size) "所有 DNS 端点都无法完成检测" else null)
            }
        }.also { job -> job.invokeOnCompletion { if (dnsProbeJob === job) dnsProbeJob = null } }
    }

    fun cancelDnsProbe() {
        dnsGeneration++
        dnsProbeJob?.cancel()
        dnsProbeJob = null
        mutableDnsProbeState.update { it.stopped() }
    }

    fun cancelForegroundDiagnostics() {
        clearIpQualityState()
        cancelDnsProbe()
    }

    fun setCustomDnsEndpoint(endpoint: String, onComplete: (String?) -> Unit) {
        val normalized = runCatching {
            io.weave.client.core.engine.MihomoFeatureCompiler.customDnsEndpoints(endpoint).joinToString("\n")
        }.getOrElse {
            onComplete(it.message ?: "自定义 DNS 地址格式无效")
            return
        }
        saveNetworkPreferences(
            "正在应用自定义加密 DNS",
            { it.copy(dnsProfile = DnsProfile.CUSTOM, customDnsEndpoint = normalized) },
            { settingsStore.selectCustomDnsEndpoint(normalized) },
            onComplete,
        )
    }

    fun setMergeDuplicates(enabled: Boolean) = saveNetworkPreferences(
        "正在应用新的自动节点策略", { it.copy(mergeDuplicates = enabled) }, { settingsStore.setMergeDuplicates(enabled) },
    )

    fun setFakeIp(enabled: Boolean) = saveNetworkPreferences(
        "正在应用解析策略", { it.copy(fakeIp = enabled) }, { settingsStore.setFakeIp(enabled) },
    )

    fun setIpv6Mode(mode: Ipv6Mode) = saveNetworkPreferences(
        "正在安全应用 IP 协议设置", { it.copy(ipv6Mode = mode) },
        { settingsStore.setIpv6Mode(mode) },
    )

    fun setBlockUdpStun(enabled: Boolean) = saveNetworkPreferences(
        if (enabled) "正在启用 UDP STUN 阻断" else "正在关闭 UDP STUN 阻断",
        { it.copy(blockUdpStun = enabled) }, { settingsStore.setBlockUdpStun(enabled) },
    )

    fun setDomesticDirect(enabled: Boolean) {
        saveRouting(
            null, enabled,
            if (enabled) "正在启用国内域名与 IP 直连" else "正在关闭国内智能直连",
        )
    }

    fun applyRoutingPreset(mainland: Boolean) {
        val preset = quickRoutingPreset(mainland)
        saveRouting(preset.mode, preset.domesticDirect, "正在安全应用新的运行模式")
    }

    internal suspend fun routingPresetSnapshot(): RoutingPresetSnapshot = withContext(Dispatchers.IO) {
        settingsStore.routingPresetSnapshot()
    }

    internal suspend fun saveRoutingPresetSlot(expected: RoutingPresetSnapshot, slot: RoutingPresetSlot, next: RoutingPreset) =
        withContext(Dispatchers.IO) { settingsStore.saveRoutingPresetSlot(expected, slot, next) }

    internal fun applyRoutingPresetSnapshot(expected: RoutingPresetSnapshot, next: RoutingPreset, onComplete: (String?) -> Unit) {
        enqueueRoutingSave("正在安全应用新的运行模式", onComplete) {
            SettingsChange(
                write = { settingsStore.applyRoutingPresetSnapshot(expected, next) },
                publish = {
                    mutableDashboard.update { it.copy(routingMode = next.mode) }
                    mutableNetworkPreferences.update {
                        it.copy(domesticDirect = next.domesticDirect, automaticStrategy = next.strategy, strategyScope = next.scope)
                    }
                },
            )
        }
    }

    private class SettingsChange(val write: () -> Unit, val publish: () -> Unit)

    private fun saveRouting(mode: RoutingMode?, domestic: Boolean?, message: String) {
        enqueueRoutingSave(message) {
            val modeChanged = mode != null && mutableDashboard.value.routingMode != mode
            val domesticChanged = domestic != null && mutableNetworkPreferences.value.domesticDirect != domestic
            if (!modeChanged && !domesticChanged) return@enqueueRoutingSave null
            SettingsChange(
                write = {
                    if (mode != null && domestic != null) settingsStore.setRoutingPreset(mode, domestic)
                    else if (mode != null) settingsStore.setRoutingMode(mode)
                    else if (domestic != null) settingsStore.setDomesticDirect(domestic)
                },
                publish = {
                    if (domestic != null) mutableNetworkPreferences.update { it.copy(domesticDirect = domestic) }
                    if (mode != null) mutableDashboard.update { it.copy(routingMode = mode) }
                },
            )
        }
    }

    private fun saveNetworkPreferences(
        message: String?,
        update: (NetworkPreferences) -> NetworkPreferences,
        write: () -> Unit,
        onComplete: (String?) -> Unit = {},
    ) {
        enqueueRoutingSave(message, onComplete) {
            val current = mutableNetworkPreferences.value
            val next = update(current)
            if (next == current) null else SettingsChange(write) { mutableNetworkPreferences.update(update) }
        }
    }

    private fun enqueueRoutingSave(
        message: String?,
        onComplete: (String?) -> Unit = {},
        change: () -> SettingsChange?,
    ) {
        val epoch = profileEpoch
        val previous = routingSave?.takeIf { it.isActive }
        val revision = ++routingWrite
        routingSave = viewModelScope.launch {
            previous?.join()
            val error = profileOwner.withLock {
                val pending = change()
                val result = if (pending == null) Result.success(Unit) else withContext(Dispatchers.IO) {
                    probeSafely {
                        if (epoch == null) pending.write()
                        else io.weave.client.data.ProfileStorage.withCurrentEpoch(getApplication(), epoch) { pending.write() }
                    }
                }
                val error = if (result.isFailure) "分流设置未能保存" else null
                if (result.isSuccess && pending != null) {
                    pending.publish()
                    if (message != null) routingReloadMessage = message
                }
                if (error != null) mutableDashboard.update { it.copy(statusMessage = error) }

                if (revision == routingWrite) {
                    val reloadMessage = routingReloadMessage
                    routingReloadMessage = null
                    if (reloadMessage != null) {
                        reloadAfterSave(reloadMessage, "已保存，请重新连接以应用分流设置", reportProgress = error == null)
                    }
                }
                error
            }
            onComplete(error)
        }
    }

    fun setWeavePalette(palette: WeavePalette) = saveNetworkPreferences(
        null, { it.copy(weavePalette = palette) }, { settingsStore.setWeavePalette(palette) },
    )

    /** Null follows the device language. */
    fun setLanguage(language: WeaveLanguage?) {
        WeaveLocales.apply(getApplication(), language)
        updateVisibleLanguage(language)
    }

    /** The platform has already confirmed an explicit legacy/follow-system picker tap. */
    internal fun recordConfirmedLanguage(language: WeaveLanguage?) {
        updateVisibleLanguage(language)
        if (language == null) settingsStore.setFollowSystemLanguage() else settingsStore.setLanguage(language)
    }

    /** Persists an explicit pre-API-33 language choice before updating in-memory UI state. */
    internal fun persistConfirmedLanguage(language: WeaveLanguage?) {
        if (language == null) settingsStore.setFollowSystemLanguage() else settingsStore.setLanguage(language)
        updateVisibleLanguage(language)
    }

    /** Refreshes a retained ViewModel when MainActivity recreates after a system locale change. */
    internal fun syncObservedLanguage(explicitLanguage: WeaveLanguage?) {
        updateVisibleLanguage(explicitLanguage)
    }

    private fun updateVisibleLanguage(language: WeaveLanguage?) {
        mutableLanguageFollowsSystem.value = language == null
        mutableLanguage.value = language
            ?: WeaveLocales.builtInSystemLanguage(WeaveLocales.systemLocales(getApplication()))
    }

    fun setSubscriptionAutoUpdate(hours: Int, unmeteredOnly: Boolean) = saveNetworkPreferences(
        message = null,
        update = { it.copy(subscriptionAutoUpdateHours = hours, subscriptionAutoUpdateUnmeteredOnly = unmeteredOnly) },
        write = { settingsStore.setSubscriptionAutoUpdate(hours, unmeteredOnly) },
        onComplete = { error ->
            if (error == null) viewModelScope.launch { syncSubscriptionSchedule() }
        },
    )

    private suspend fun syncSubscriptionSchedule() {
        val request = ++subscriptionScheduleSync
        val application = getApplication<Application>()
        val warning = withContext(Dispatchers.IO) {
            val accepted = probeSafely {
                io.weave.client.subscription.SubscriptionUpdateScheduler.sync(application)
            }.getOrDefault(false)
            if (accepted) null else {
                val context = probeSafely { WeaveLocales.wrap(application) }.getOrDefault(application)
                context.getString(io.weave.client.R.string.subscription_auto_update_schedule_failed)
            }
        }
        if (warning != null && request == subscriptionScheduleSync) {
            mutableDashboard.update { it.copy(statusMessage = warning) }
        }
    }

    fun setBypassDirectApps(enabled: Boolean) = saveNetworkPreferences(
        "正在应用直连应用绕过设置", { it.copy(bypassDirectApps = enabled) },
        { settingsStore.setBypassDirectApps(enabled) },
    )

    fun setBootstrapDns(value: io.weave.client.domain.BootstrapDns) = saveNetworkPreferences(
        "正在应用引导 DNS", { it.copy(bootstrapDns = value) }, { settingsStore.setBootstrapDns(value) },
    )

    fun setReconnectAfterBoot(enabled: Boolean) = saveNetworkPreferences(
        null, { it.copy(reconnectAfterBoot = enabled) }, { settingsStore.setReconnectAfterBoot(enabled) },
    )

    fun setSystemHttpProxy(enabled: Boolean) = saveNetworkPreferences(
        if (enabled) "正在启用系统 HTTP 代理" else "正在关闭系统 HTTP 代理",
        { it.copy(systemHttpProxy = enabled) }, { settingsStore.setSystemHttpProxy(enabled) },
    )

    fun setLanSharing(enabled: Boolean) {
        val message = if (enabled) "正在开启局域网共享" else "正在关闭局域网共享"
        enqueueRoutingSave(message) {
            if (mutableNetworkPreferences.value.lanSharing == enabled) return@enqueueRoutingSave null
            SettingsChange(
                write = {
                    if (enabled) settingsStore.enableLanSharing() else settingsStore.setLanSharing(false)
                },
                publish = {
                    hideLanCredentials()
                    mutableNetworkPreferences.update { it.copy(lanSharing = enabled) }
                },
            )
        }
    }

    private val mutableLanCredentials = MutableStateFlow<Pair<String, String>?>(null)
    val lanCredentials = mutableLanCredentials.asStateFlow()
    private var lanCredentialRequest = 0L

    fun hideLanCredentials() {
        lanCredentialRequest++
        mutableLanCredentials.value = null
    }

    fun revealLanCredentials() {
        if (!mutableNetworkPreferences.value.lanSharing) return
        val epoch = profileEpoch
        val request = ++lanCredentialRequest
        viewModelScope.launch {
            val read = withContext(Dispatchers.IO) { probeSafely { settingsStore.lanProxyCredentials() } }
            if (request != lanCredentialRequest || epoch != profileEpoch || !mutableNetworkPreferences.value.lanSharing) return@launch
            read.onSuccess { mutableLanCredentials.value = it }
                .onFailure { mutableDashboard.update { it.copy(statusMessage = "无法读取局域网共享凭据") } }
        }
    }

    fun addAppRoute(epoch: String, app: InstalledApp, target: RouteTarget, onComplete: (Result<Unit>) -> Unit) =
        addAppRoutes(epoch, listOf(app), target, onComplete)

    internal fun applyAppPlan(
        epoch: String, base: List<AppRoute>, changes: Map<String, AppRoute?>, done: (Result<Unit>) -> Unit,
    ) {
        changeAppRoutes(epoch, "正在安全应用新的应用分流", done) { profile ->
            if (base != profile.routes || changes.values.filterNotNull().map { it.target }.distinct().any {
                !it.hasLiveSubscriptionExit(profile.subscriptions, profile.nodes, profile.groups)
            }) throw StaleProfileEditor()
            if (changes.any { (pkg, next) -> next == null && !notVisible(getApplication(), pkg) }) {
                throw StaleProfileEditor()
            }
            plannedRoutes(base, changes)
        }
    }

    internal fun addAppRoutes(epoch: String, apps: List<InstalledApp>, target: RouteTarget, onComplete: (Result<Unit>) -> Unit) {
        changeAppRoutes(epoch, "正在安全应用新的应用分流", onComplete) { profile ->
            val packages = apps.mapTo(hashSetOf()) { it.packageName }
            if (apps.size !in 1..AppPickerFilter.MAX_BATCH_SIZE || packages.size != apps.size ||
                profile.routes.any { it.packageName in packages } ||
                !target.hasLiveSubscriptionExit(profile.subscriptions, profile.nodes, profile.groups)
            ) throw StaleProfileEditor()
            profile.routes + apps.map { app ->
                AppRoute(packageName = app.packageName, appName = app.label, monogram = app.monogram,
                    target = target, tint = app.tint)
            }
        }
    }

    internal suspend fun readManualBatch() = subscriptionRepository.manualBatchRows()
    internal suspend fun saveManualBatch(rows: List<io.weave.client.subscription.ManualBatchRow>, prefix: String?,
        setTag: Boolean, tag: String?) {
        startupJob.join()
        profileOwner.withLock {
            subscriptionRepository.editManualBatch(rows, prefix, setTag, tag)
            probeSafely { withContext(Dispatchers.IO) { groupProfile.read() } }.onSuccess(::publishGroupProfile)
            rows.forEach { healthCache.remove(it.sourceId) }
        }
    }

    internal suspend fun readManualNode(id: String, copyNode: String?) =
        if (copyNode == null) subscriptionRepository.loadManualSocks(id) else subscriptionRepository.copyNode(id, copyNode)

    internal suspend fun saveManualNode(id: String?, copying: Boolean, expected: io.weave.client.subscription.SubscriptionRepository.ManualEditor?,
        draft: io.weave.client.subscription.ManualNodeDraft) {
        startupJob.join()
        profileOwner.withLock {
            val saved = if (id == null || copying) subscriptionRepository.createManualSocks(draft, id, expected)
                else subscriptionRepository.editManualSocks(id, checkNotNull(expected), draft)
            // The node is persisted. A UI refresh failure must not invite an unsafe duplicate retry.
            probeSafely { withContext(Dispatchers.IO) { groupProfile.read() } }.onSuccess(::publishGroupProfile)
                .onFailure { mutableSubscriptions.update { list -> list.filterNot { it.id == saved.id } + saved } }
            healthCache.remove(saved.id)
            mutableDashboard.update { it.copy(statusMessage = "手动节点已保存") }
        }
    }

    internal suspend fun importLinks(
        epoch: String, links: List<ImportLine>, progress: (Int, Boolean) -> Unit,
    ) = viewModelScope.async {
        startupJob.join()
        require(links.size in 1..8)
        val saved = linkedSetOf<String>()
        for (link in links) {
            val created = probeSafely {
                check(profileEpoch == epoch)
                subscriptionRepository.importRemoteOnce(epoch, link.title, link.url)
            }.getOrNull()
            if (created != null) saved += created.id
            progress(link.number, created != null)
        }
        if (saved.isNotEmpty() && profileEpoch == epoch) {
            probeSafely {
                refreshSubscriptionsAndReferences(saved, epoch)
                if (profileEpoch == epoch) reloadAfterSave("订阅已导入，正在安全更新运行配置", ReloadRequestWarning)
            }.onFailure { mutableDashboard.update { it.copy(statusMessage = NodeRefreshWarning) } }
        }
    }.await()

    fun importSubscription(name: String, url: String) {
        importWithAccount { account -> subscriptionRepository.importText(name, url, account) }
    }

    fun importSubscriptionFile(name: String, uri: Uri) {
        importWithAccount { account -> subscriptionRepository.importFile(name, uri, account) }
    }

    private var accountImport: (suspend (OpenVpnAccount?) -> Subscription)? = null

    private fun importWithAccount(importer: suspend (OpenVpnAccount?) -> Subscription) {
        if (mutableImportState.value.running) return
        accountImport = importer
        runSubscriptionImport { importer(null) }
    }

    fun retryImportWithAccount(user: String, password: String) {
        val importer = accountImport.takeIf { mutableImportState.value.needsAccount } ?: return
        runSubscriptionImport { importer(OpenVpnAccount(user, password)) }
    }

    fun previewClientImportFile(name: String, uri: Uri) = runClientImportPreview {
        subscriptionRepository.previewMigrationFile(name, uri)
    }

    fun listKaringSubscriptions(uri: Uri) {
        if (mutableClientImportState.value.running) return
        mutableClientImportState.value = ClientImportState(running = true)
        viewModelScope.launch {
            startupJob.join()
            try { mutableClientImportState.value = ClientImportState(catalogue = subscriptionRepository.listKaringSubscriptions(uri)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutableClientImportState.value = ClientImportState(error = error.message ?: "订阅导入失败") }
        }
    }

    fun previewClientSourceSelection(token: String, ids: Set<String>) {
        val state = mutableClientImportState.value
        if (state.running || state.catalogue?.token != token) return
        mutableClientImportState.value = state.copy(running = true, error = null, batchPreview = null)
        viewModelScope.launch {
            try { mutableClientImportState.value = state.copy(batchPreview = subscriptionRepository.previewClientSourceSelection(token, ids), error = null) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutableClientImportState.value = state.copy(error = error.message ?: "订阅导入失败", batchPreview = null) }
        }
    }

    fun applyClientSourceSelection(token: String) {
        val state = mutableClientImportState.value
        if (state.running || state.batchPreview?.token != token) return
        applyReviewedClientImport(state, batch = true) { onCommitted ->
            subscriptionRepository.applyClientSourceSelection(token, onCommitted)
        }
    }

    fun previewClientImportText(name: String, text: String) = runClientImportPreview {
        subscriptionRepository.previewMigrationText(name, text)
    }

    fun quickImportClientText(text: String) {
        val state = mutableClientImportState.value
        if (state.running) return
        applyReviewedClientImport(ClientImportState(), batch = false) { onCommitted ->
            startupJob.join()
            // Some source apps copy a heading and an HTTPS subscription link on separate lines.
            val source = if (text.length <= (32 * 1024)) {
                withContext(Dispatchers.IO) {
                    io.weave.client.subscription.ExternalImportParser.fromSharedText(text)
                        as? io.weave.client.subscription.ExternalImport.Remote
                }
            } else null
            val preview = subscriptionRepository.previewMigrationText(source?.suggestedName.orEmpty(), source?.url ?: text)
            listOf(subscriptionRepository.applyMigrationPreview(preview.token) { onCommitted(listOf(it)) })
        }
    }

    fun previewClientImportQrImage(name: String, uri: Uri) = runClientImportPreview {
        subscriptionRepository.previewMigrationText(name, qrCodeImageReader.read(uri))
    }

    private fun runClientImportPreview(read: suspend () -> io.weave.client.subscription.MigrationPreview) {
        if (mutableClientImportState.value.running) return
        mutableClientImportState.value = ClientImportState(running = true)
        viewModelScope.launch {
            startupJob.join()
            try {
                mutableClientImportState.value = ClientImportState(preview = read())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                mutableClientImportState.value = ClientImportState(error = error.message ?: "订阅导入失败")
            }
        }
    }

    fun applyClientImport(token: String) {
        val state = mutableClientImportState.value
        if (state.running || state.preview?.token != token) return
        applyReviewedClientImport(state, batch = false) { onCommitted ->
            listOf(subscriptionRepository.applyMigrationPreview(token) { onCommitted(listOf(it)) })
        }
    }

    private fun applyReviewedClientImport(
        state: ClientImportState,
        batch: Boolean,
        save: suspend (onCommitted: (List<Subscription>) -> Unit) -> List<Subscription>,
    ) {
        val active = state.copy(running = true, error = null)
        mutableClientImportState.value = active
        viewModelScope.launch {
            var changedNodeIds: Set<String>? = null
            finishReviewedClientImport(
                state = mutableClientImportState,
                active = active,
                batch = batch,
                save = save,
                onSaved = { subscriptions ->
                    mutableSubscriptions.update { (it + subscriptions).distinctBy(Subscription::id) }
                    mutableDashboard.update {
                        it.copy(hasUsableSubscription = mutableSubscriptions.value.any { row -> row.hasRuntimePayload })
                    }
                },
                readNodes = { saved ->
                    val ids = if (subscriptionsLoaded) saved.mapTo(linkedSetOf(), Subscription::id) else null
                    changedNodeIds = ids
                    withContext(Dispatchers.IO) {
                        if (ids == null) subscriptionRepository.loadNodes()
                        else ids.flatMap(subscriptionRepository::loadNodes)
                    }
                },
                onNodes = { nodes ->
                    val ids = changedNodeIds
                    mutableNodes.update { existing ->
                        if (ids == null) nodes else existing.filterNot { it.subscriptionId in ids } + nodes
                    }
                },
                requestReload = {
                    if (WeaveVpnService.reloadAfterSave(getApplication())) {
                        mutableDashboard.update { it.copy(statusMessage = "订阅已导入，正在安全更新运行配置") }
                    }
                },
            )
        }
    }

    fun resetClientImport() {
        if (mutableClientImportState.value.running) return
        subscriptionRepository.discardMigrationPreview()
        mutableClientImportState.value = ClientImportState()
    }

    fun importSubscriptionQr(name: String, rawValue: String) {
        runSubscriptionImport {
            subscriptionRepository.importQr(name, rawValue)
        }
    }

    fun importSubscriptionQrImage(name: String, uri: Uri) {
        runSubscriptionImport {
            subscriptionRepository.importQr(name, qrCodeImageReader.read(uri))
        }
    }

    fun openSubscriptionEditor(subscriptionId: String): Boolean {
        if (mutableEditorState.value.running) return false
        val epoch = profileEpoch ?: return false
        discardUpdatePreview()
        val read = ++subscriptionEditorRead
        subscriptionEditorEpoch = epoch
        mutableEditorState.value = SubscriptionEditorState(subscriptionId = subscriptionId, loading = true)
        viewModelScope.launch {
            val loaded = probeSafely { subscriptionRepository.loadEditor(subscriptionId) }
            val current = mutableEditorState.value
            if (read != subscriptionEditorRead || current.subscriptionId != subscriptionId || !current.loading) return@launch
            mutableEditorState.value = when {
                epoch != profileEpoch ->
                    SubscriptionEditorState(subscriptionId = subscriptionId, error = StaleProfileEditor().message)
                else -> loaded.fold(
                    onSuccess = { SubscriptionEditorState(subscriptionId = subscriptionId, editor = it) },
                    onFailure = {
                        SubscriptionEditorState(subscriptionId = subscriptionId, error = it.message ?: "无法打开订阅")
                    },
                )
            }
        }
        refreshSubscriptionHealth(subscriptionId)
        return true
    }

    fun closeSubscriptionEditor() {
        discardUpdatePreview()
        if (!mutableEditorState.value.running) {
            // Explicitly discard the decrypted source URL when the editor closes.
            subscriptionEditorRead++
            subscriptionEditorEpoch = null
            mutableEditorState.value = SubscriptionEditorState()
            passiveHealthReadGeneration++
            mutableSubscriptionHealth.value = SubscriptionHealthState()
        }
    }

    fun checkSubscriptionHealth(subscriptionId: String) {
        if (mutableEditorState.value.subscriptionId == subscriptionId) startSubscriptionHealthCheck(subscriptionId)
    }

    internal fun checkRouteSubscriptionHealth(owner: Any, subscriptionId: String) {
        if (routeHealthSelection == (owner to subscriptionId)) startSubscriptionHealthCheck(subscriptionId)
    }

    private fun canShowSubscriptionHealth(subscriptionId: String): Boolean =
        mutableSubscriptionHealth.value.subscriptionId == subscriptionId &&
            (mutableEditorState.value.subscriptionId == subscriptionId || routeHealthSelection?.second == subscriptionId)

    private fun startSubscriptionHealthCheck(subscriptionId: String) {
        if (subscriptionHealthJob?.isActive == true) {
            if (activeHealthSubscriptionId == subscriptionId) return
            // The latest request wins; the engine retires the replaced test as well.
            subscriptionHealthJob?.cancel()
        }
        passiveHealthReadGeneration++
        val revision = VpnRuntimeState.snapshot.value.revision
        if (!VpnRuntimeState.acceptsEvidence(revision)) {
            mutableSubscriptionHealth.value = SubscriptionHealthState(
                subscriptionId = subscriptionId,
                error = "连接 VPN 后才能通过当前出口测试节点",
            )
            return
        }
        mutableSubscriptionHealth.update {
            it.copy(
                subscriptionId = subscriptionId,
                running = true,
                error = null,
            )
        }
        activeHealthSubscriptionId = subscriptionId
        val measuredCatalog = mutableNodes.value
        subscriptionHealthJob = viewModelScope.launch {
            val archive = io.weave.client.core.quality.AndroidProbeHistory.archive(getApplication())
            val link = io.weave.client.core.quality.AndroidProbeHistory.transport(getApplication())
            val consent = withContext(Dispatchers.IO) {
                try { archive.consent() } catch (_: java.io.IOException) { null }
            }
            withContext(Dispatchers.IO) {
                CoreClient.healthCheckSubscription(subscriptionId)
            }.onSuccess { nodes ->
                if (!VpnRuntimeState.acceptsEvidence(revision)) return@onSuccess
                val result = SubscriptionHealthState(
                    subscriptionId = subscriptionId,
                    nodes = nodes,
                    checkedAtMillis = System.currentTimeMillis(),
                )
                if (consent != null) withContext(Dispatchers.IO) {
                    if (!VpnRuntimeState.acceptsEvidence(revision)) return@withContext
                    val checkedAt = requireNotNull(result.checkedAtMillis)
                    try {
                        val day = io.weave.client.core.quality.AndroidProbeHistory.day(checkedAt)
                        archive.record(consent.token, day, io.weave.client.core.quality.AndroidProbeHistory.today(),
                            checkedAt, subscriptionId, nodes, measuredCatalog,
                            if (link == io.weave.client.core.quality.AndroidProbeHistory.transport(getApplication())) link
                            else io.weave.client.core.quality.ProbeTransport.ALL)
                    } catch (_: java.io.IOException) {
                        // A history write must not discard the live result.
                    }
                }
                if (!VpnRuntimeState.acceptsEvidence(revision)) return@onSuccess
                healthCache[subscriptionId] = result
                if (canShowSubscriptionHealth(subscriptionId)) {
                    mutableSubscriptionHealth.value = result
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                if (!VpnRuntimeState.acceptsEvidence(revision) || !canShowSubscriptionHealth(subscriptionId)) return@onFailure
                // Keep the last successful measurements visible when a later manual run
                // fails (for example during a transient captive portal or weak signal).
                val needsProbeLoad = error.message?.contains("未被当前运行配置加载") == true
                val reloadDispatched = if (needsProbeLoad) {
                    runCatching {
                        WeaveVpnService.reload(getApplication(), probeSubscriptionIds = setOf(subscriptionId))
                    }.isSuccess
                } else {
                    false
                }
                mutableSubscriptionHealth.update { previous ->
                    previous.copy(
                        subscriptionId = subscriptionId,
                        running = false,
                        error = if (needsProbeLoad && reloadDispatched) {
                            "正在载入该订阅，运行配置更新后请再次测速"
                        } else {
                            error.message ?: "节点检测失败，已保留上次结果"
                        },
                    )
                }
            }
        }
    }

    private fun refreshSubscriptionHealth(subscriptionId: String) {
        val readGeneration = ++passiveHealthReadGeneration
        val revision = VpnRuntimeState.snapshot.value.revision
        if (!VpnRuntimeState.acceptsEvidence(revision)) {
            mutableSubscriptionHealth.value = SubscriptionHealthState(subscriptionId = subscriptionId)
            return
        }

        val current = mutableSubscriptionHealth.value
        val running = activeHealthSubscriptionId == subscriptionId && subscriptionHealthJob?.isActive == true
        if (running && current.subscriptionId == subscriptionId && current.running) return
        val cached = healthCache[subscriptionId]
        if (running || cached != null || current.subscriptionId != subscriptionId) {
            mutableSubscriptionHealth.value = (cached ?: SubscriptionHealthState(subscriptionId = subscriptionId))
                .copy(running = running)
        }
        if (running || cached != null) return

        viewModelScope.launch {
            val nodes = withContext(Dispatchers.IO) {
                CoreClient.querySubscriptionHealth(subscriptionId)
            }
            if (readGeneration != passiveHealthReadGeneration ||
                mutableEditorState.value.subscriptionId != subscriptionId ||
                mutableSubscriptionHealth.value.subscriptionId != subscriptionId ||
                !VpnRuntimeState.acceptsEvidence(revision)
            ) return@launch
            mutableSubscriptionHealth.value = if (nodes == null) {
                SubscriptionHealthState(
                    subscriptionId = subscriptionId,
                    error = "该订阅未被当前运行配置加载；设为出口后可检测",
                )
            } else {
                SubscriptionHealthState(
                    subscriptionId = subscriptionId,
                    nodes = nodes,
                )
            }
        }
    }

    internal fun selectRouteHealthSubscription(owner: Any, subscriptionId: String?) {
        val previous = routeHealthSelection
        if (subscriptionId == null) {
            if (previous?.first !== owner) return
            routeHealthSelection = null
            passiveHealthReadGeneration++
            val editorId = mutableEditorState.value.subscriptionId
            if (editorId == null) mutableSubscriptionHealth.value = SubscriptionHealthState()
            else refreshSubscriptionHealth(editorId)
            return
        }
        routeHealthSelection = owner to subscriptionId
        passiveHealthReadGeneration++
        if (mutableSubscriptionHealth.value.subscriptionId == subscriptionId) return
        mutableSubscriptionHealth.value = (healthCache[subscriptionId]
            ?: SubscriptionHealthState(subscriptionId = subscriptionId)).copy(
                running = activeHealthSubscriptionId == subscriptionId && subscriptionHealthJob?.isActive == true,
            )
    }

    fun renameSubscription(subscriptionId: String, name: String) {
        val epoch = subscriptionEditorEpoch ?: return
        runSubscriptionMutation(
            subscriptionId = subscriptionId,
            successMessage = { "订阅名称已更新" },
        ) {
            subscriptionRepository.rename(subscriptionId, name, epoch)
        }
    }

    internal fun previewSubscriptionCheckpoint(id: String, generation: String) = prepareUpdatePreview(id) {
        subscriptionRepository.previewCheckpoint(id, generation)
    }

    fun replaceSubscriptionRemote(subscriptionId: String, name: String, url: String) {
        val epoch = subscriptionEditorEpoch ?: return
        prepareUpdatePreview(subscriptionId) {
            subscriptionRepository.previewRemote(subscriptionId, name, url, epoch)
        }
    }

    fun replaceSubscriptionFile(subscriptionId: String, name: String, uri: Uri) {
        prepareUpdatePreview(subscriptionId) {
            subscriptionRepository.previewFile(subscriptionId, name, uri)
        }
    }

    private var pendingUndo: GroupProfileStore.Undo? = null
    private var undoExpiry: Job? = null
    internal class UndoOffer(val deadline: Long, val message: String)
    private val mutableUndo = MutableStateFlow<UndoOffer?>(null)
    internal val undoOffer = mutableUndo.asStateFlow()

    private fun clearUndo() {
        undoExpiry?.cancel()
        undoExpiry = null
        mutableUndo.value = null
        pendingUndo?.deleted?.clear()
        pendingUndo = null
    }

    private fun offerUndo(undo: GroupProfileStore.Undo, message: String) {
        clearUndo()
        pendingUndo = undo
        mutableUndo.value = UndoOffer(android.os.SystemClock.elapsedRealtime() + 10_000L, message)
        undoExpiry = viewModelScope.launch {
            delay(10_000)
            if (pendingUndo === undo) clearUndo()
        }
    }

    internal fun undoSubscriptionDeletion(offer: UndoOffer) {
        if (offer !== mutableUndo.value) return
        if (android.os.SystemClock.elapsedRealtime() >= offer.deadline) {
            clearUndo()
            return
        }
        val undo = pendingUndo ?: return
        pendingUndo = null
        clearUndo()
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                profileOwner.withLock {
                    probeSafely { withContext(Dispatchers.IO) { groupProfile.undoDelete(undo) } }
                        .onSuccess { (snapshot, favorites) ->
                            publishGroupProfile(snapshot)
                            mutableFavoriteNodes.value = favorites
                            viewModelScope.launch { syncSubscriptionSchedule() }
                            reloadAfterSave("订阅已导入，正在安全更新运行配置", ReloadRequestWarning)
                        }.onFailure {
                            mutableDashboard.update { it.copy(statusMessage = "无法撤销删除") }
                        }
                }
            } finally {
                undo.deleted.clear()
            }
        }
    }

    internal suspend fun saveOrder(epoch: String, previous: List<String>, ids: List<String>) =
        viewModelScope.async {
            profileOwner.withLock {
                val snapshot = withContext(Dispatchers.IO) {
                    ProfileStorage.withCurrentEpoch(getApplication(), epoch) {
                        subscriptionRepository.saveOrder(ids, previous)
                        groupProfile.read()
                    }
                }
                publishGroupProfile(snapshot)
            }
        }.await()

    internal suspend fun hasOtherFixedExit(ref: NodeRef): Boolean = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        HotspotStore(app).read().node == ref ||
            ServiceExitStore(app).book().let { book ->
                book.exits.values.any { it.fixedRef() == ref } || book.custom.any { it.target.fixedRef() == ref }
            } ||
            io.weave.client.data.NetworkProfileStore(app).read().profiles.appRules.any { it.pinned.fixedRef() == ref } ||
            LanShareGrantStore(app).active().any { it.node == ref }
    }

    internal suspend fun nodeDetails(node: ProxyNode, expected: SubscriptionSecretStore.OptionsEditor) =
        withContext(Dispatchers.IO) {
            NodeDetails.read(subscriptionRepository.nodeFields(node, expected))
        }

    internal suspend fun nodeLink(node: ProxyNode, expected: SubscriptionSecretStore.OptionsEditor) =
        withContext(Dispatchers.IO) {
            NodeShareLink.export(subscriptionRepository.nodeFields(node, expected))
        }

    internal suspend fun subscriptionOptions(id: String) = withContext(Dispatchers.IO) {
        subscriptionRepository.optionsEditor(id)
    }

    internal suspend fun saveSubscriptionOptions(id: String,
        initial: io.weave.client.subscription.SubscriptionSecretStore.OptionsEditor,
        next: io.weave.client.subscription.SubscriptionOptions) = viewModelScope.async {
        profileOwner.withLock {
            val snapshot = withContext(Dispatchers.IO) {
                ProfileStorage.withCurrentEpoch(getApplication(), initial.epoch) {
                    subscriptionRepository.saveOptions(id, initial, next)
                    groupProfile.read()
                }
            }
            publishGroupProfile(snapshot)
            if (initial.unreadable || initial.options.hiddenWords != next.hiddenWords ||
                initial.options.hiddenIds != next.hiddenIds || initial.options.maxMultiplier != next.maxMultiplier) {
                reloadAfterSave("订阅已安全更新", ReloadRequestWarning, reportProgress = false)
            }
        }
    }.await()

    fun deleteSubscription(subscriptionId: String, onComplete: (Boolean) -> Unit = {}) {
        val current = mutableEditorState.value
        if (current.running || current.subscriptionId != subscriptionId) return
        val active = current.copy(running = true, error = null)
        mutableEditorState.value = active

        val epoch = subscriptionEditorEpoch
        viewModelScope.launch {
            var deletedOk = false
            profileOwner.withLock {
                val removal = withContext(Dispatchers.IO) {
                    probeSafely { groupProfile.deleteSubscription(checkNotNull(epoch) { "订阅仍在读取" }, subscriptionId) }
                }
                removal.onSuccess { (deletedName, persisted, favorites, missingRequiredProxy, undo) ->
                    deletedOk = true
                    healthCache.remove(subscriptionId)
                    publishGroupProfile(persisted)
                    viewModelScope.launch { syncSubscriptionSchedule() }
                    mutableFavoriteNodes.value = favorites
                    val message = "已删除订阅「${deletedName.subscriptionNameOr(UNNAMED_SUBSCRIPTION)}」"
                    offerUndo(undo, message)
                    mutableDashboard.update { it.copy(statusMessage = message) }
                    mutableEditorState.compareAndSet(active, SubscriptionEditorState())
                    val runtime = VpnRuntimeState.snapshot.value
                    if (runtime.state == ConnectionState.DISCONNECTED) return@onSuccess
                    try {
                        if (missingRequiredProxy && !runtime.systemManagedSession) {
                            // Only the service can confirm shutdown. Until then report just the saved deletion.
                            WeaveVpnService.stop(getApplication(), afterProxyDeletion = true)
                        } else {
                            // Includes a pending start and Android-managed sessions, which reject ordinary stops.
                            WeaveVpnService.reload(getApplication())
                            mutableDashboard.update { it.copy(statusMessage = "订阅已删除，正在安全更新运行配置") }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        mutableDashboard.update { it.copy(statusMessage = "无法确认现有 VPN 状态；可在系统设置中查看或断开。") }
                    }
                }
                .onFailure { error ->
                    val message = error.message ?: "订阅删除失败"
                    if (mutableEditorState.compareAndSet(active, active.copy(running = false, error = message))) {
                        mutableDashboard.update { it.copy(statusMessage = message) }
                    }
                }
            }
            onComplete(deletedOk)
        }
    }

    internal val subscriptionFiles by lazy { io.weave.client.transfer.SubscriptionFiles(getApplication(), subscriptionRepository) }

    // Confirmation is the commit point. A configuration change after this tap must not
    // cancel the subsequent refresh or label an already committed import as a failure.
    internal suspend fun addSubscriptionFile(preview: io.weave.client.transfer.SubscriptionFiles.Preview): Boolean =
        viewModelScope.async {
            startupJob.join()
            profileOwner.withLock {
                subscriptionFiles.add(preview)
                probeSafely { withContext(Dispatchers.IO) { groupProfile.read() } }
                    .onSuccess(::publishGroupProfile).isSuccess
            }
        }.await()

    fun startLanExport(selectedIds: Set<String>) {
        if (mutableLanTransferState.value.running) return
        val selection = selectedIds.toSet()
        val revision = ++lanExportRevision
        mutableLanTransferState.value = LanTransferState(running = true)
        lanExportJob = viewModelScope.launch {
            startupJob.join()
            runCatching {
                withContext(Dispatchers.IO) {
                    val owner = currentCoroutineContext()
                    val items = subscriptionRepository.exportForLanTransfer(selection)
                    val plaintext = LanTransferCodec.encode(items)
                    try {
                        owner.ensureActive()
                        val link = lanTransferServer.start(plaintext, ensureActive = owner::ensureActive) { delivered ->
                            viewModelScope.launch {
                                if (revision == lanExportRevision) {
                                    mutableLanTransferState.value = LanTransferState(
                                        message = if (delivered) "传输完成" else "发送设备拒绝了传输或链接已失效",
                                    )
                                }
                            }
                        }
                        link to items.map { it.name }
                    } finally {
                        plaintext.fill(0)
                    }
                }
            }.onSuccess { (link, names) ->
                mutableLanTransferState.value = LanTransferState(
                    sharedNames = names,
                    exportLink = link.encode(),
                    confirmationCode = link.confirmationCode(),
                    message = "一次性链接将在 5 分钟或导入一次后失效",
                )
            }.onFailure { error ->
                if (error is CancellationException) throw error
                lanTransferServer.stop()
                mutableLanTransferState.value = LanTransferState(
                    error = error.message ?: "无法启动局域网导出",
                )
            }
        }
    }

    fun stopLanExport() {
        lanExportRevision++
        lanExportJob?.cancel()
        lanExportJob = null
        lanTransferServer.stop()
        mutableLanTransferState.value = LanTransferState()
    }

    internal fun closeLanExportIfOpen() {
        if (lanExportJob?.isActive == true || mutableLanTransferState.value.exportLink.isNotBlank()) stopLanExport()
    }

    fun importLanTransfer(rawLink: String, confirmationCode: String, observedScanRevision: Long = 0L) {
        val current = mutableLanTransferState.value
        if (current.running || !canSubmitLanImport(observedScanRevision, current.pendingLinkRevision)) return
        closeLanExportIfOpen()
        val scan = LanTransferState(pendingLink = current.pendingLink, pendingLinkRevision = current.pendingLinkRevision)
        mutableLanTransferState.value = scan.copy(running = true)
        viewModelScope.launch {
            probeSafely {
                val link = LanTransferLink.parse(rawLink)
                link.requireConfirmation(confirmationCode)
                val items = withContext(Dispatchers.IO) {
                        val plaintext = LanTransferCodec.open(LanTransferClient.fetch(link), link.key)
                    try {
                        LanTransferCodec.decode(plaintext)
                    } finally {
                        plaintext.fill(0)
                    }
                }
                subscriptionRepository.importFromLanTransfer(items)
            }.onSuccess { imported ->
                val refreshed = probeSafely { refreshSubscriptionsAndReferences(imported.mapTo(linkedSetOf()) { it.id }) }
                val warning = if (refreshed.isFailure) "订阅读取失败，请重新打开应用"
                    else reloadAfterSave("局域网订阅已导入，正在安全更新运行配置", ReloadRequestWarning)
                mutableLanTransferState.value = LanTransferState(
                    imported = true,
                    message = "已安全同步 ${imported.size} 个订阅；同源订阅已原位更新",
                    error = warning,
                )
            }.onFailure { error ->
                mutableLanTransferState.value = scan.copy(
                    error = if (error is java.io.IOException) "局域网导入失败" else error.message ?: "局域网导入失败",
                )
            }
        }
    }

    fun importLanTransferQr(rawLink: String) {
        if (mutableLanTransferState.value.running) return
        closeLanExportIfOpen()
        mutableLanTransferState.value = LanTransferState(running = true)
        viewModelScope.launch {
            runCatching {
                val link = LanTransferLink.parse(rawLink)
                link.encode()
            }.onSuccess { rawLink ->
                mutableLanTransferState.value = LanTransferState(
                    pendingLink = rawLink,
                    pendingLinkRevision = ++lanScanRevision,
                    // Do not derive or prefill the code from the QR payload: the six digits are
                    // deliberately an out-of-band confirmation shown on the sending device.
                    message = "二维码已读取，请输入发送设备显示的 6 位短码后导入",
                )
            }.onFailure { error ->
                mutableLanTransferState.value = LanTransferState(
                    error = error.message ?: "局域网二维码导入失败",
                )
            }
        }
    }

    fun importPendingLanTransfer(confirmationCode: String) {
        val pending = mutableLanTransferState.value
        if (pending.pendingLink.isBlank()) return
        importLanTransfer(pending.pendingLink, confirmationCode, pending.pendingLinkRevision)
    }

    fun resetLanTransferMessage() {
        mutableLanTransferState.update { it.copy(error = null, message = null) }
    }

    internal suspend fun refreshQuota(id: String) {
        refreshQuotaForBatch(id, profileEpoch ?: return, requireEnabled = false)
    }

    internal suspend fun refreshQuotaForBatch(id: String, epoch: String, requireEnabled: Boolean = true) {
        check(profileEpoch == epoch)
        val before = mutableSubscriptions.value.single { it.id == id && it.remote && (!requireEnabled || it.enabled) }
        val fresh = subscriptionRepository.refreshQuota(id, epoch)
        check(epoch == profileEpoch && mutableSubscriptions.value.any { it == before || it == fresh })
        mutableSubscriptions.update { items ->
            items.map { if (it.id == id && it == before) it.copy(quota = fresh.quota) else it }
        }
    }

    fun refreshAllRemoteSubscriptions() = refreshRemoteSubscriptions(requestedIds = null)

    fun refreshRemoteSubscription(subscriptionId: String) = refreshSingle(subscriptionId, false)

    internal fun retryViaProxy(subscriptionId: String) {
        if (subscriptionId in mutableSubscriptionRefreshState.value.failedIds &&
            VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED) refreshSingle(subscriptionId, true)
    }

    private fun refreshSingle(subscriptionId: String, onceViaProxy: Boolean) {
        if (mutableSubscriptionRefreshState.value.running || mutableEditorState.value.running ||
            mutableUpdatePreview.value != null) return
        val subscription = mutableSubscriptions.value.firstOrNull { it.id == subscriptionId && it.remote } ?: return
        val previous = mutableSubscriptionRefreshState.value.results
        if (mutableEditorState.value.subscriptionId != subscriptionId) passiveHealthReadGeneration++
        subscriptionEditorEpoch = profileEpoch ?: return
        // Only the opaque ID enters editor state; source credentials stay in the repository.
        mutableEditorState.value = SubscriptionEditorState(subscriptionId = subscriptionId)
        mutableSubscriptionRefreshState.value = SubscriptionRefreshState(
            running = true, total = 1, currentId = subscriptionId, currentName = subscription.name,
        )
        prepareUpdatePreview(subscriptionId, onComplete = { offered ->
            mutableSubscriptionRefreshState.value = SubscriptionRefreshState(
                total = 1, failed = if (offered) 0 else 1,
                message = if (offered) "订阅已准备好，请确认更新" else "订阅修改失败",
                results = listOf(SubscriptionRefreshResult(subscriptionId, subscription.name,
                    succeeded = false, reviewRequired = offered)),
            ).forLibrary(mutableSubscriptions.value, previous)
        }) { subscriptionRepository.previewRemoteRefresh(subscriptionId, onceViaProxy) }
    }

    fun refreshMatchingSubscriptions(ids: Set<String>) {
        if (ids.isNotEmpty()) refreshRemoteSubscriptions(ids, enabledOnly = true)
    }

    fun retryFailedRemoteSubscriptions(requestedIds: Set<String>) {
        val remaining = mutableSubscriptionRefreshState.value.remainingFailures(requestedIds)
        if (remaining.isNotEmpty()) refreshRemoteSubscriptions(requestedIds = remaining)
    }

    private var subscriptionBatchJob: Job? = null

    fun cancelSubscriptionBatch() {
        if (!mutableSubscriptionRefreshState.value.canCancel) return
        mutableSubscriptionRefreshState.update { it.copy(canCancel = false) }
        subscriptionBatchJob?.cancel()
    }

    private fun refreshRemoteSubscriptions(requestedIds: Set<String>?, enabledOnly: Boolean = false) {
        if (mutableSubscriptionRefreshState.value.running || mutableEditorState.value.running ||
            mutableUpdatePreview.value != null) return
        val epoch = profileEpoch ?: return
        val previous = mutableSubscriptionRefreshState.value.results
        mutableSubscriptionRefreshState.value = SubscriptionRefreshState(
            running = true,
            canCancel = true,
            message = "正在检查 HTTPS 远程订阅",
        )
        subscriptionBatchJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val committed = linkedMapOf<String, String>()
            var message = "没有可刷新的 HTTPS 远程订阅"
            var keepUnprocessed = requestedIds != null
            try {
                val remoteIds = withContext(Dispatchers.IO) { subscriptionRepository.loadRemoteIds() }
                val current = mutableSubscriptions.value
                val eligible = if (enabledOnly) current.filter { it.enabled } else current
                val targets = SubscriptionRefreshBatch.selectTargets(eligible, remoteIds, requestedIds)
                if (targets.isEmpty()) return@launch
                val names = targets.associate { it.id to it.name }
                mutableSubscriptionRefreshState.update { it.copy(total = targets.size, message = null) }
                val progress = SubscriptionRefreshBatch.run(
                    targets = targets,
                    refresh = { id ->
                        // Capture the receipt before returning to Main. A tap on Cancel can
                        // cancel that dispatcher handoff even after the write is durable.
                        withContext(Dispatchers.IO) {
                            subscriptionRepository.refreshRemote(id, epoch)
                            committed[id] = names.getValue(id)
                        }
                    },
                    onUpdated = {},
                    onProgress = progress@{ current, outcome ->
                        if (epoch != profileEpoch) return@progress
                        mutableSubscriptionRefreshState.update {
                            it.copy(
                                currentId = current?.id, currentName = current?.name,
                                completed = outcome.completed, failed = outcome.failed, results = outcome.results,
                            )
                        }
                    },
                )
                val (completed, failed) = progress.completed to progress.failed
                message = when {
                    failed > 0 -> "已完成 $completed 个，$failed 个失败"
                    progress.reviewCount > 0 -> "订阅节点有变化，请在详情中预览后更新"
                    else -> "已刷新 $completed 个远程订阅"
                }
            } catch (cancelled: CancellationException) {
                message = "已停止订阅刷新"
                keepUnprocessed = true
                throw cancelled
            } catch (_: Exception) {
                message = "订阅修改失败"
                if (epoch == profileEpoch) mutableSubscriptionRefreshState.update { it.copy(failed = maxOf(1, it.failed)) }
            } finally {
                withContext(NonCancellable) {
                    // Ordinary cancellation keeps receipts. A restored profile owns a new batch.
                    if (epoch != profileEpoch) return@withContext
                    mutableSubscriptionRefreshState.update { it.copy(canCancel = false) }
                    if (committed.isNotEmpty()) {
                        val refreshed = probeSafely { refreshSubscriptionsAndReferences(committed.keys, epoch) }
                        if (epoch != profileEpoch) return@withContext
                        val reloadWarning = reloadAfterSave("订阅刷新完成，正在安全更新运行配置", ReloadRequestWarning)
                        message = reloadWarning ?: if (refreshed.isFailure) SavedDetailsRefreshWarning else message
                    }
                    mutableSubscriptionRefreshState.update { state ->
                        val reported = state.results.mapTo(hashSetOf()) { it.subscriptionId }
                        val missing = committed.entries.filterNot { it.key in reported }
                        state.copy(
                            running = false, currentId = null, currentName = null, message = message,
                            completed = state.completed + missing.size,
                            results = state.results + missing.map { (id, name) -> SubscriptionRefreshResult(id, name, true) },
                        ).forLibrary(mutableSubscriptions.value, if (keepUnprocessed) previous else emptyList())
                    }
                    mutableDashboard.update { it.copy(statusMessage = message) }
                }
            }
        }
    }

    fun clearSubscriptionRefreshMessage() {
        if (!mutableSubscriptionRefreshState.value.running) {
            mutableSubscriptionRefreshState.value = SubscriptionRefreshState()
        }
    }

    private var privacyGeneration = 0L

    private fun invalidateDiagnostics() {
        // Retire this request before marking its last result historical. A late callback
        // must not promote an old result after an observed exit or path change.
        clearIpQualityState()
        mutablePrivacyDns.update { it.copy(stale = it.path != null) }
        mutableLeaks.update { it.copy(stale = it.report != null) }
        mutableIpQualityState.update { it.copy(stale = it.report != null) }
        mutableCommonEndpointState.update { it.copy(stale = it.report != null) }
        mutableDownloadState.value = DownloadProbeState()
        linkCheckJob?.cancel()
        mutableLinkCheck.value = null
    }

    /** One request through the tunnel, only when the user taps the line on Home. */
    fun checkLink() {
        if (linkCheckJob?.isActive == true) return
        val revision = VpnRuntimeState.snapshot.value.revision
        if (!VpnRuntimeState.acceptsEvidence(revision)) return
        val network = io.weave.client.core.diagnostics.DiagnosticNetwork.capture(getApplication()) ?: return
        mutableLinkCheck.value = LinkCheck(running = true)
        linkCheckJob = viewModelScope.launch {
            val started = android.os.SystemClock.elapsedRealtime()
            val result = withContext(Dispatchers.IO) { probeSafely { CommonEndpointProbe(network).checkLink() } }
            // A quick answer still lets the dashes run long enough to be seen.
            delay(500 - (android.os.SystemClock.elapsedRealtime() - started))
            if (!VpnRuntimeState.acceptsEvidence(revision)) return@launch
            val latency = result.getOrNull()
            mutableLinkCheck.value = LinkCheck(running = false, latencyMs = latency)
            if (latency != null) VpnRuntimeState.confirmReachable(revision)
        }
    }

    private fun isAnyDiagnosticRunning(): Boolean =
        privacyProbeJob?.isActive == true ||
            downloadProbeJob?.isActive == true ||
            mutablePrivacyDns.value.running ||
            mutableLeaks.value.running ||
            mutableIpQualityState.value.running ||
            mutableCommonEndpointState.value.running

    fun runIpQualityProbe() = launchPrivacyDiagnostic(runDns = true, runExit = true, runSites = true, runLeaks = true)

    fun runLeakProbe() = launchPrivacyDiagnostic(runLeaks = true)

    fun runDnsPathProbe() = launchPrivacyDiagnostic(runDns = true)

    fun runExitOnlyProbe() = launchPrivacyDiagnostic(runExit = true)

    fun runSitesOnlyProbe() = launchPrivacyDiagnostic(runSites = true)

    private fun launchPrivacyDiagnostic(
        runDns: Boolean = false, runExit: Boolean = false, runSites: Boolean = false, runLeaks: Boolean = false,
    ) {
        if (isAnyDiagnosticRunning()) return
        val runtime = VpnRuntimeState.snapshot.value
        val pathRevision = runtime.revision
        val network = io.weave.client.core.diagnostics.DiagnosticNetwork.capture(getApplication())
        if (network == null || !VpnRuntimeState.acceptsEvidence(pathRevision)) {
            if (runDns) mutablePrivacyDns.value = PrivacyDnsState(failure = PrivacyDnsFailure.NO_TUNNEL)
            if (runLeaks) mutableLeaks.value = LeakProbeState(unavailable = true)
            if (runExit) mutableIpQualityState.value = IpQualityProbeState(error = "网络尚未就绪，请连接并等待恢复后重试")
            if (runSites) mutableCommonEndpointState.value = CommonEndpointProbeState(error = "网络尚未就绪，请连接并等待恢复后重试")
            return
        }
        // Keep the last completed report visible while a refresh runs. Replacing it with an
        // empty loading state made the evidence card flash between “—” and a spinner and gave no
        // useful information during a slow IPv6 or captive-portal probe.
        if (runExit) mutableIpQualityState.update { it.copy(running = true, error = null) }
        if (runSites) mutableCommonEndpointState.update { it.copy(running = true, error = null, progress = emptyList()) }
        if (runDns) mutablePrivacyDns.update { it.copy(running = true, failure = null) }
        if (runLeaks) mutableLeaks.update { it.copy(running = true, unavailable = false) }
        val generation = ++privacyGeneration
        fun stillCurrent() = generation == privacyGeneration && VpnRuntimeState.acceptsEvidence(pathRevision)
        privacyProbeJob = viewModelScope.launch {
            val preferences = mutableNetworkPreferences.value
            val effectiveIpMode = runtime.appliedTunIpMode() ?: preferences.ipv6Mode
            coroutineScope {
                if (runDns) {
                    launch {
                        val result = probeSafely {
                            io.weave.client.core.diagnostics.CoreApi(getApplication()).probeActiveDns(!effectiveIpMode.ipv4Enabled)
                        }
                        if (stillCurrent()) mutablePrivacyDns.value = result.fold(
                            onSuccess = { PrivacyDnsState(path = it, stale = false) },
                            onFailure = { PrivacyDnsState(failure = PrivacyDnsFailure.QUERY_FAILED) },
                        )
                    }
                }
                if (runLeaks) launch {
                    val result = probeSafely {
                        io.weave.client.core.diagnostics.LeakProbe(getApplication(), network, effectiveIpMode).run()
                    }
                    if (stillCurrent()) mutableLeaks.value = LeakProbeState(report = result.getOrNull(), unavailable = result.isFailure)
                }
                val ipDeferred = if (runExit) {
                    async(Dispatchers.IO) {
                        probeSafely {
                            IpQualityProbe(network).run(
                                ipv6Mode = effectiveIpMode,
                                onProgress = { partial ->
                                    withContext(Dispatchers.Main) {
                                        if (stillCurrent()) {
                                            mutableIpQualityState.update { state ->
                                                state.copy(report = partial, stale = false)
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                } else null
                val endpointDeferred = if (runSites) {
                    async(Dispatchers.IO) {
                        probeSafely {
                            CommonEndpointProbe(network).run(onResult = { result ->
                                withContext(Dispatchers.Main) {
                                    if (stillCurrent()) mutableCommonEndpointState.update { state ->
                                        // The report UI already renders fixed endpoint slots in order.
                                        state.copy(progress = state.progress + result)
                                    }
                                }
                            })
                        }
                    }
                } else null
                // Publish each independent result as soon as it settles. A broken IPv6 endpoint
                // must not hide already-completed site reachability evidence (and vice versa).
                if (ipDeferred != null) {
                    launch {
                        ipDeferred.await().onSuccess { report ->
                            if (!stillCurrent()) return@onSuccess
                            mutableIpQualityState.update {
                                it.copy(running = false, report = report, error = null, stale = false)
                            }
                        }.onFailure { error ->
                            if (!stillCurrent()) return@onFailure
                            mutableIpQualityState.update {
                                it.copy(
                                    running = false,
                                    error = error.message ?: "IP 质量检测失败",
                                )
                            }
                        }
                    }
                }
                if (endpointDeferred != null) {
                    launch {
                        endpointDeferred.await().onSuccess { report ->
                            if (!stillCurrent()) return@onSuccess
                            if (report.availableCount > 0) VpnRuntimeState.confirmReachable(pathRevision)
                            mutableCommonEndpointState.update {
                                it.copy(running = false, report = report, error = null, stale = false, progress = emptyList())
                            }
                        }.onFailure { error ->
                            if (!stillCurrent()) return@onFailure
                            mutableCommonEndpointState.update {
                                it.copy(
                                    running = false,
                                    error = error.message ?: "常用站点检测失败",
                                )
                            }
                        }
                    }
                }
            }
        }.also { job ->
            job.invokeOnCompletion {
                if (privacyProbeJob === job) privacyProbeJob = null
            }
        }
    }

    fun cancelActiveDiagnosticProbe() {
        if (downloadProbeJob?.isActive == true) {
            downloadProbeJob?.cancel()
            downloadProbeJob = null
            mutableDownloadState.update { it.copy(running = false) }
            return
        }
        clearIpQualityState()
    }

    fun clearIpQualityState() {
        privacyGeneration++
        downloadProbeJob?.cancel()
        downloadProbeJob = null
        mutableDownloadState.update { it.copy(running = false) }
        privacyProbeJob?.cancel()
        privacyProbeJob = null
        mutablePrivacyDns.update { it.stopped() }
        mutableLeaks.update { it.stopped() }
        mutableIpQualityState.update { it.stopped() }
        mutableCommonEndpointState.update { it.stopped() }
    }

    fun runDownloadProbe() {
        if (downloadProbeJob?.isActive == true || privacyProbeJob?.isActive == true) return
        val revision = VpnRuntimeState.snapshot.value.revision
        val network = io.weave.client.core.diagnostics.DiagnosticNetwork.capture(getApplication())
        if (network == null || !VpnRuntimeState.acceptsEvidence(revision)) {
            mutableDownloadState.value = DownloadProbeState(error = "网络尚未就绪，请连接并等待恢复后重试")
            return
        }
        mutableDownloadState.update { it.copy(running = true, error = null) }
        val generation = privacyGeneration
        downloadProbeJob = viewModelScope.launch {
            probeSafely {
                val limit = withContext(Dispatchers.IO) {
                    io.weave.client.data.NetworkProfileStore(getApplication()).read().profiles.sampleMiB
                }
                check(limit in 1..4)
                val probe = io.weave.client.core.diagnostics.DownloadProbe(network)
                val core = io.weave.client.core.diagnostics.CoreApi(getApplication())
                val results = mutableListOf<io.weave.client.core.diagnostics.DownloadMeasurement>()
                repeat(limit) {
                    check(generation == privacyGeneration && VpnRuntimeState.acceptsEvidence(revision))
                    val transport = AndroidProbeHistory.transport(getApplication())
                    val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
                    val path = async(Dispatchers.IO) {
                        ready.await()
                        probeSafely {
                            ThroughputSamples.identify(core.connections().connections, android.os.Process.myUid(), mutableNodes.value)
                        }.getOrNull()
                    }
                    try {
                        val measured = probe.run { ready.complete(Unit) }
                        val node = path.await()
                        check(generation == privacyGeneration && VpnRuntimeState.acceptsEvidence(revision))
                        if (node != null && transport == AndroidProbeHistory.transport(getApplication())) {
                            ThroughputSamples.record(node, transport, measured)
                        }
                        results.add(measured)
                    } finally { path.cancel() }
                }
                results.last().copy(
                    bytes = results.sumOf { it.bytes },
                    elapsedNanos = results.sumOf { it.elapsedNanos },
                    headersNanos = results.sumOf { it.headersNanos },
                )
            }.onSuccess {
                    if (generation == privacyGeneration && VpnRuntimeState.acceptsEvidence(revision))
                        mutableDownloadState.value = DownloadProbeState(measurement = it)
                }
                .onFailure {
                    if (generation == privacyGeneration && VpnRuntimeState.acceptsEvidence(revision))
                        mutableDownloadState.value = DownloadProbeState(error = "下载测速失败")
                }
        }
    }

    private suspend fun <T> probeSafely(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private fun runSubscriptionImport(externalPreviewId: String? = null, importer: suspend () -> Subscription) {
        if (mutableImportState.value.running) return
        val active = SubscriptionImportState(running = true, externalPreviewId = externalPreviewId)
        mutableImportState.value = active

        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            finishSubscriptionWrite(
                save = { startupJob.join(); importer() },
                refresh = { subscription ->
                    refreshSubscriptionsAndReferences(subscription.id)
                    val name = subscription.name.subscriptionNameOr(UNNAMED_SUBSCRIPTION)
                    mutableDashboard.update { it.copy(statusMessage =
                        subscription.skippedAtImport?.copy(subscription = name)?.encode()
                            ?: "已安全导入「$name」") }
                    reloadAfterSave("订阅已导入，正在安全更新运行配置", ReloadRequestWarning)
                },
                onSaved = { subscription, refreshed ->
                    if (!refreshed) {
                        mutableSubscriptions.update { current ->
                            if (current.any { it.id == subscription.id }) current else current + subscription
                        }
                        mutableDashboard.update {
                            it.copy(hasUsableSubscription = mutableSubscriptions.value.any { row -> row.hasRuntimePayload })
                        }
                    }
                    mutableImportState.compareAndSet(active, active.copy(running = false, completedId = subscription.id))
                    if (!refreshed) mutableDashboard.update { it.copy(statusMessage = NodeRefreshWarning) }
                },
                onNotSaved = { error ->
                    val needsAccount = error is OpenVpnCredentialsNeeded
                    mutableImportState.compareAndSet(active, active.copy(running = false, needsAccount = needsAccount,
                        error = if (needsAccount) null else error?.message ?: if (error != null) "订阅导入失败" else null))
                    // Exception messages may contain a subscription URL or source payload. Log locations only.
                    if (error != null) android.util.Log.e("WeaveImport", generateSequence<Throwable>(error) { it.cause }
                        .take(4).joinToString("\nCaused by: ") { cause ->
                            cause.javaClass.name + "\n" + cause.stackTrace.take(16).joinToString("\n")
                        })
                },
            )
        }
    }

    fun resetImportState(expectedCompletion: SubscriptionImportState? = null) {
        val current = mutableImportState.value
        if (!current.running && (expectedCompletion == null || current === expectedCompletion)) {
            accountImport = null
            mutableImportState.compareAndSet(current, SubscriptionImportState())
        }
    }

    private fun <T : Any> runSubscriptionMutation(
        subscriptionId: String,
        successMessage: (T) -> String,
        mutation: suspend () -> T,
    ) {
        val current = mutableEditorState.value
        if (current.running || current.subscriptionId != subscriptionId) return
        val active = current.copy(running = true, error = null)
        val epoch = subscriptionEditorEpoch ?: return
        val refreshAtWriteStart = mutableSubscriptionRefreshState.value
        mutableEditorState.value = active

        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var refreshedEditor: EditableSubscription? = null
            var reloadWarning: String? = null
            finishSubscriptionWrite(
                save = mutation,
                refresh = { result ->
                    val message = successMessage(result)
                    refreshSubscriptionsAndReferences(setOf(subscriptionId), epoch)
                    if (epoch != profileEpoch) return@finishSubscriptionWrite
                    refreshedEditor = subscriptionRepository.loadEditor(subscriptionId)
                    if (epoch != profileEpoch) return@finishSubscriptionWrite
                    mutableDashboard.update { it.copy(statusMessage = message) }
                    reloadWarning = reloadAfterSave("$message，正在安全更新运行配置", ReloadRequestWarning)
                },
                onSaved = { result, refreshed ->
                    if (epoch != profileEpoch) return@finishSubscriptionWrite
                    val warning = if (refreshed) reloadWarning else SavedDetailsRefreshWarning
                    if (result is SubscriptionUpdate) {
                        val message = warning ?: successMessage(result)
                        mutableSubscriptionRefreshState.update { state ->
                            if (state === refreshAtWriteStart) state.withCommittedUpdate(subscriptionId, message) else state
                        }
                    }
                    val renamed = result as? Subscription
                    if (mutableEditorState.value === active) {
                        if (renamed != null && !refreshed) {
                            mutableSubscriptions.update { list -> list.map { if (it.id == renamed.id) it.copy(name = renamed.name) else it } }
                        }
                        mutableEditorState.value = active.copy(
                            running = false,
                            editor = refreshedEditor ?: renamed?.let { active.editor?.copy(name = it.name) } ?: active.editor,
                            revision = active.revision + 1,
                            error = warning,
                            audit = (result as? SubscriptionUpdate)?.audit,
                        )
                        if (!refreshed) mutableDashboard.update { it.copy(statusMessage = warning) }
                    }
                },
                onNotSaved = { error ->
                    if (mutableEditorState.value === active) mutableEditorState.value = active.copy(
                        running = false,
                        error = error?.message ?: if (error != null) "订阅修改失败" else null,
                        audit = (error as? SubscriptionGuardException)?.audit,
                    )
                },
            )
        }
    }

    private suspend fun refreshSubscriptionsAndReferences(subscriptionId: String) =
        refreshSubscriptionsAndReferences(setOf(subscriptionId))

    private suspend fun refreshSubscriptionsAndReferences(ids: Set<String>, expectedEpoch: String? = null) {
        profileOwner.withLock {
            val epoch = profileEpoch
            if (expectedEpoch != null && expectedEpoch != epoch) return
            val current = withContext(Dispatchers.IO) {
                try {
                    if (epoch == null) groupProfile.read() else groupProfile.refreshReferences(epoch)
                } catch (_: StaleProfileEditor) {
                    groupProfile.read()
                }
            }
            ids.forEach { healthCache.remove(it) }
            publishGroupProfile(current)
        }
        syncSubscriptionSchedule()
    }

    /** The write is durable. Return any dispatch warning for the owning screen as well as the snackbar. */
    private fun reloadAfterSave(
        message: String,
        warning: String = SavedReloadWarning,
        reportProgress: Boolean = true,
    ): String? {
        try {
            if (!WeaveVpnService.reloadAfterSave(getApplication())) return null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutableDashboard.update { it.copy(statusMessage = warning) }
            return warning
        }
        if (reportProgress) mutableDashboard.update { it.copy(statusMessage = message) }
        return null
    }


    // Custom proxy groups and chains -----------------------------------------------------------

    suspend fun saveCustomGroup(epoch: String, group: CustomProxyGroup, previous: CustomProxyGroup?): Result<Unit> {
        val normalized = runCatching { CustomProxyGroupValidator.normalize(group) }.getOrElse { return Result.failure(it) }
        return changeCustomGroup(epoch, normalized.id, previous, normalized)
    }

    suspend fun deleteCustomGroup(epoch: String, group: CustomProxyGroup): Result<Unit> =
        changeCustomGroup(epoch, group.id, group, null)

    private suspend fun changeCustomGroup(
        epoch: String, id: String, previous: CustomProxyGroup?, replacement: CustomProxyGroup?,
    ): Result<Unit> = viewModelScope.async {
        profileOwner.withLock {
            if (epoch != profileEpoch) return@withLock Result.failure(StaleProfileEditor())
            val saved = withContext(Dispatchers.IO) {
                probeSafely { groupProfile.change(epoch, id, previous, replacement) }
            }
            saved.onSuccess {
                publishGroupProfile(it)
                // The disk commit is already complete. A service-launch rejection must not
                // report the draft as unsaved (or invite the user to submit it a second time).
                reloadAfterSave("正在应用自定义策略组")
            }.onFailure {
                if (it is StaleProfileEditor) {
                    withContext(Dispatchers.IO) { probeSafely { groupProfile.read() } }.onSuccess(::publishGroupProfile)
                }
            }.map { Unit }
        }
    }.await()

    private fun retireSubscriptionSession() {
        clearUndo()
        mutableGroupProfileEpoch.value = null
        subscriptionBatchJob?.cancel()
        subscriptionPreviewJob?.cancel()
        subscriptionRepository.discardReview()
        mutableUpdatePreview.value = null
        subscriptionEditorRead++
        subscriptionEditorEpoch = null
        mutableEditorState.value = SubscriptionEditorState()
        mutableSubscriptionRefreshState.value = SubscriptionRefreshState()
        passiveHealthReadGeneration++
        subscriptionHealthJob?.cancel()
        subscriptionHealthJob = null
        activeHealthSubscriptionId = null
        healthCache.clear()
        mutableSubscriptionHealth.value = SubscriptionHealthState()
    }

    private fun publishGroupProfile(profile: GroupProfileStore.Snapshot) {
        if (profileEpoch != null && profileEpoch != profile.epoch) retireSubscriptionSession()
        mutableGroupProfileEpoch.value = profile.epoch
        mutableCustomGroups.value = profile.groups
        mutableSubscriptions.value = profile.subscriptions
        mutableNodes.value = profile.nodes
        mutableRoutes.value = profile.routes
        val hasUsableSubscription = profile.subscriptions.any { it.hasRuntimePayload }
        mutableDashboard.update { it.copy(defaultRouteTarget = profile.defaultTarget, hasUsableSubscription = hasUsableSubscription) }
    }

    private fun changeAppRoutes(
        epoch: String, message: String, onComplete: (Result<Unit>) -> Unit,
        edit: (GroupProfileStore.Snapshot) -> List<AppRoute>,
    ) = applyRouteChange(message, onComplete) { groupProfile.changeRoutes(epoch, edit) }

    private fun applyRouteChange(
        message: String, onComplete: (Result<Unit>) -> Unit,
        write: () -> GroupProfileStore.Snapshot?,
    ) {
        viewModelScope.launch {
            profileOwner.withLock {
                val saved = withContext(Dispatchers.IO) {
                    probeSafely {
                        write()
                    }
                }
                saved.onSuccess { profile ->
                    if (profile != null) {
                        publishGroupProfile(profile)
                        reloadAfterSave(message)
                    }
                }.onFailure { error ->
                    if (error is StaleProfileEditor) {
                        withContext(Dispatchers.IO) { probeSafely { groupProfile.read() } }.onSuccess(::publishGroupProfile)
                    }
                }
                onComplete(saved.map { Unit })
            }
        }
    }

    // Encrypted backup --------------------------------------------------------------------------

    private val mutableBackupState = MutableStateFlow(BackupState())
    val backupState = mutableBackupState.asStateFlow()
    private var pendingRestore: io.weave.client.transfer.WeaveBackup.RestorePlan? = null
    private var backupGeneration = 0L

    fun exportBackup(target: Uri, passphrase: CharArray) {
        if (mutableBackupState.value.running) { passphrase.fill('\u0000'); return }
        val generation = ++backupGeneration
        mutableBackupState.value = BackupState(running = true)
        viewModelScope.launch {
            val result = try { withContext(Dispatchers.IO) {
                probeSafely {
                    val application = getApplication<Application>()
                    val encrypted = java.io.File.createTempFile("backup-", ".pending", application.cacheDir)
                    try {
                        encrypted.outputStream().buffered().use { backup.exportTo(it, passphrase) }
                        currentCoroutineContext().ensureActive()
                        application.contentResolver.openOutputStream(target, "wt")?.use { destination ->
                            encrypted.inputStream().use { it.copyTo(destination) }
                        } ?: error("无法写入所选文件")
                    } finally {
                        encrypted.delete()
                    }
                }
            } } finally { passphrase.fill('\u0000') }
            if (generation != backupGeneration) return@launch
            mutableBackupState.value = result.fold(
                onSuccess = { BackupState(message = "备份已导出；请妥善保管文件和密码") },
                onFailure = { BackupState(error = it.message ?: "备份导出失败") },
            )
        }
    }

    fun readBackup(source: Uri, passphrase: CharArray) {
        if (mutableBackupState.value.running) { passphrase.fill('\u0000'); return }
        val generation = ++backupGeneration
        mutableBackupState.value = BackupState(running = true)
        viewModelScope.launch {
            val result = try { withContext(Dispatchers.IO) {
                probeSafely {
                    val bytes = io.weave.client.transfer.readBackupDocument {
                        getApplication<Application>().contentResolver.openInputStream(source)
                    }
                    val entries = io.weave.client.transfer.BackupCodec.decrypt(bytes, passphrase)
                    backup.prepareRestore(entries)
                }
            } } finally { passphrase.fill('\u0000') }
            if (generation != backupGeneration) return@launch
            result.onSuccess { plan ->
                pendingRestore = plan
                mutableBackupState.value = BackupState(preview = plan.preview)
            }.onFailure {
                pendingRestore = null
                mutableBackupState.value = BackupState(error = it.message ?: "无法读取备份")
            }
        }
    }

    /** Saves something that only the generated configuration depends on, then applies it to a running VPN. */
    private suspend fun <T> editConfiguration(write: suspend () -> T): T {
        val result = profileOwner.withLock { withContext(Dispatchers.IO) { write() } }
        reloadAfterSave("正在安全应用新规则", reportProgress = false)
        return result
    }

    internal val serviceRoutes: ServiceRouteSource by lazy {
        object : ServiceRouteSource {
            private val exits = ServiceExitStore(getApplication())
            private val catalogs = ServiceCatalogStore(getApplication())
            private val rules = LocalRouteRuleStore(getApplication())

            override suspend fun load() = withContext(Dispatchers.IO) {
                val lists = catalogs.read()
                val book = exits.book()
                ServiceRoutes(book.exits, lists.catalog, lists.downloaded, rules.snapshot(), book.custom)
            }
            override suspend fun setCustom(expected: List<io.weave.client.routing.CustomService>, next: List<io.weave.client.routing.CustomService>) = editConfiguration {
                io.weave.client.data.ProfileStorage.access(getApplication<Application>()) {
                    val current = exits.book()
                    check(current.custom == expected)
                    exits.save(current.copy(custom = next))
                }
            }
            override suspend fun setExit(category: ServiceCategory, target: RouteTarget?) = editConfiguration {
                ProfileStorage.access(getApplication<Application>()) {
                    val current = exits.book()
                    val updated = if (target == null) current.exits - category else current.exits + (category to target)
                    exits.save(current.copy(exits = updated))
                }
            }
            override suspend fun update() {
                // The download may take a while and must not hold up other edits.
                withContext(Dispatchers.IO) { catalogs.update() }
                reloadAfterSave("正在安全应用新规则", reportProgress = false)
            }
            override suspend fun rollBack() { editConfiguration { catalogs.rollBack() } }
        }
    }

    internal val configOverride: OverrideSource by lazy {
        object : OverrideSource {
            private val store = ConfigOverrideStore(getApplication())
            override suspend fun load() = withContext(Dispatchers.IO) { store.read() }
            override suspend fun save(value: ConfigOverrideStore.Saved) = editConfiguration { store.save(value) }
        }
    }

    internal suspend fun duplicateNodes(): List<DuplicateRow> = withContext(Dispatchers.IO) {
        val names = subscriptionRepository.loadMetadata().associate { it.id to it.name }
        MihomoConfigAssembler(getApplication()).duplicateNodes().map {
            DuplicateRow(names[it.keptSubscription].orEmpty(), it.keptName, names[it.subscription].orEmpty(), it.name)
        }
    }

    private val overlays by lazy { ClashOverlayStore(getApplication(), subscriptionRepository) }

    internal suspend fun reviewOverlay(source: String): ClashOverlayStore.Review =
        withContext(Dispatchers.IO) { overlays.preview(source) }

    internal suspend fun applyOverlay(plan: ClashOverlayStore.Review, selection: ClashRouteOverlay.Selection) =
        editOverlay { overlays.apply(plan, selection) }

    internal suspend fun undoOverlay(undo: ClashOverlayStore.Undo) = editOverlay { overlays.undo(undo) }

    private suspend fun <T> editOverlay(write: () -> T): T = profileOwner.withLock {
        val applied = withContext(Dispatchers.IO) { write() }
        LocalDataEvents.restored()
        probeSafely { withContext(Dispatchers.IO) { groupProfile.read() } }.onSuccess(::publishGroupProfile)
        applied
    }

    private val dav by lazy {
        WebDavSnapshots(io.weave.client.subscription.SubscriptionDNSResolver.forContext(getApplication())::resolve)
    }

    internal fun exchangeBackup(folder: DavFolder?, action: DavAction, version: String?, password: CharArray) {
        if (mutableBackupState.value.running) {
            password.fill('\u0000')
            return
        }
        val generation = ++backupGeneration
        pendingRestore = null
        mutableBackupState.value = BackupState(running = true)
        viewModelScope.launch {
            val app = getApplication<Application>()
            var preview: WeaveBackup.RestorePlan? = null
            val result = try {
                withContext(Dispatchers.IO) {
                    when (action) {
                        DavAction.LIST -> BackupState(versions = dav.list(requireNotNull(folder)))
                        DavAction.UPLOAD -> {
                            val saved = dav.upload(requireNotNull(folder), backup.export(password))
                            BackupState(message = app.getString(R.string.dav_done, saved))
                        }
                        DavAction.READ, DavAction.CACHED -> {
                            val name = requireNotNull(version)
                            val data = if (action == DavAction.CACHED) {
                                io.weave.client.transfer.DavSync(app).incoming(name)
                            } else dav.download(requireNotNull(folder), name)
                            val plan = backup.prepareRestore(io.weave.client.transfer.BackupCodec.decrypt(data, password))
                            preview = plan
                            BackupState(preview = plan.preview)
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: DavConflict) {
                BackupState(error = app.getString(R.string.dav_conflict))
            } catch (_: Exception) {
                BackupState(error = app.getString(R.string.dav_error))
            } finally { password.fill('\u0000') }
            if (generation == backupGeneration) {
                pendingRestore = preview
                mutableBackupState.value = result
            }
        }
    }

    internal fun confirmRestore(scope: WeaveBackup.Scope = WeaveBackup.Scope.ALL) {
        if (mutableBackupState.value.running) return
        val entries = pendingRestore ?: return
        pendingRestore = null
        val generation = ++backupGeneration
        mutableBackupState.update { it.copy(running = true, error = null) }
        viewModelScope.launch {
            profileOwner.withLock {
                val result = withContext(Dispatchers.IO) { probeSafely { backup.restore(entries, scope) } }
                result.onSuccess {
                    // Retire old drafts even if re-reading the newly committed backup fails.
                    retireSubscriptionSession()
                    finishCommittedBackupUi(
                        refresh = ::reloadLocalState,
                        stillCurrent = { generation == backupGeneration },
                    ) { completed ->
                        LocalDataEvents.restored()
                        val warning = completed.error ?: reloadAfterSave("正在应用恢复的配置")
                        mutableBackupState.value = completed.copy(error = warning)
                    }
                }.onFailure {
                    if (generation == backupGeneration) mutableBackupState.value = BackupState(error = it.message ?: "恢复失败，请重新预览后重试")
                }
            }
        }
    }

    /** Dismiss only idle UI; a confirmed restore owns the state until its reread settles. */
    fun discardBackupState(): Boolean {
        if (mutableBackupState.value.running) return false
        backupGeneration++
        pendingRestore = null
        mutableBackupState.value = BackupState()
        return true
    }

    /** Re-reads every local store after a restore. */
    private suspend fun reloadLocalState() {
        val (profile, settings) = withContext(Dispatchers.IO) {
            io.weave.client.data.ProfileStorage.access(getApplication()) {
                groupProfile.read() to settingsStore.uiSnapshot()
            }
        }
        publishGroupProfile(profile)
        mutableNetworkPreferences.value = settings.routing.network
        if (!settings.routing.network.lanSharing) mutableLanCredentials.value = null
        mutableFavoriteNodes.value = settings.favorites
        mutableDashboard.update { it.copy(routingMode = settings.routing.mode) }
        syncSubscriptionSchedule()
    }

    override fun onCleared() {
        clearUndo()
        importDraft.close()
        if (appUpdateOwner.isInitialized()) appUpdates.close()
        cancelForegroundDiagnostics()
        lanTransferServer.stop()
        super.onCleared()
    }

    private companion object {
        const val SavedReloadWarning = "已保存，但未能发起 VPN 配置重载。请重新连接以应用更改。"
        const val INSTALLED_APP_CACHE_IDLE_MS = 120_000L
        const val TRAFFIC_HISTORY_SAMPLES = 40
    }
}
