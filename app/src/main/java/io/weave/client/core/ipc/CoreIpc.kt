package io.weave.client.core.ipc

import android.os.Bundle
import io.weave.client.core.control.LiveControl
import io.weave.client.core.control.LiveControls
import io.weave.client.core.hotspot.AccessState
import io.weave.client.core.hotspot.HotspotDevice
import io.weave.client.core.hotspot.HotspotProblem
import io.weave.client.core.hotspot.HotspotStage
import io.weave.client.core.hotspot.HotspotStatus
import io.weave.client.core.hotspot.HotspotWifi
import io.weave.client.core.diagnostics.AppConnectionTrace
import io.weave.client.core.diagnostics.DirectExposure
import io.weave.client.core.diagnostics.PrivacyConfiguration
import io.weave.client.core.control.ExitSignal
import io.weave.client.core.engine.EngineRuntimeSnapshot
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsTransport
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.RetainedConfiguration
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.SessionTraffic

/**
 * Message contract between the UI process and [CoreControlService] in `:vpn`.
 *
 * The service is not exported, so only Weave's own UID can bind. Payloads carry the same
 * redacted data the UI already showed in-process: no node endpoints, credentials or hostnames.
 */
internal object CoreIpc {
    const val MSG_REGISTER = 1
    const val MSG_UNREGISTER = 2
    const val MSG_STATE = 3
    const val MSG_CONFIRM_REACHABLE = 4
    const val MSG_QUERY_RUNTIME = 10
    const val MSG_QUERY_HEALTH = 11
    const val MSG_RUN_HEALTH_CHECK = 12
    const val MSG_TIMER = 13
    const val MSG_CONTROLS = 14
    const val MSG_HOTSPOT = 15
    const val MSG_METERED = 16
    const val MSG_TRACE_START = 20
    const val MSG_TRACE_STOP = 21
    const val MSG_TRACE_CLEAR = 22
    const val MSG_TRACE_SNAPSHOT = 23
    const val MSG_LIVE_OWNERS = 24
    const val MSG_QUERY_UPDATE_ROUTE = 25
    const val MSG_REPLY = 100

    const val KEY_TRACE_DEADLINE = "trace_deadline"
    const val KEY_PROCESS = "vpn_process"
    const val KEY_PID = "vpn_pid"
    const val KEY_ERROR = "error"
    const val KEY_PRESENT = "present"
    const val KEY_SUBSCRIPTION_ID = "subscription_id"
    const val KEY_REVISION = "revision"
    const val KEY_LOCKDOWN = "lockdown"
    internal const val KEY_ALWAYS_ON = "always_on"
    internal const val KEY_CONNECTED_SINCE = "connected_since"
    private const val KEY_SYSTEM_MANAGED_SESSION = "system_managed_session"

    private const val KEY_STATE = "state"
    private const val KEY_MESSAGE = "message"
    private const val KEY_PATH = "path"
    private const val KEY_RETAINED_MODE = "retained_mode"
    private const val KEY_RELOAD_FAILURE = "reload_failure"
    private const val KEY_PRIVACY = "installed_privacy"
    private const val KEY_TUN_IP_MODE = "tun_ip_mode"
    private const val KEY_GRANT_RECEIPTS = "configured_grants"
    private const val TRACE_UIDS = "uids"
    private const val TRACE_PROTOCOLS = "protocols"
    private const val TRACE_PORTS = "ports"
    private const val TRACE_TIMES = "times"
    private const val HEALTH_NAMES = "names"
    private const val HEALTH_PROTOCOLS = "protocols"
    private const val HEALTH_STATS = "stats"
    private const val HEALTH_COLUMNS = 6

    fun encodeState(snapshot: VpnRuntimeSnapshot, lockdown: Boolean?, alwaysOn: Boolean? = null): Bundle = Bundle().apply {
        putString(KEY_STATE, snapshot.state.name)
        putString(KEY_MESSAGE, snapshot.message)
        putLong(KEY_REVISION, snapshot.revision)
        putString(KEY_PATH, snapshot.pathStatus.name)
        putString(KEY_TUN_IP_MODE, snapshot.installedTunIpMode?.name)
        snapshot.installedPrivacy?.takeIf {
            snapshot.state == ConnectionState.CONNECTED && it.ipv6Mode == snapshot.installedTunIpMode
        }?.let { config ->
            putBundle(KEY_PRIVACY, Bundle().apply {
                putString("dns", config.dnsProfile.name)
                putString("transport", config.dnsTransport?.name)
                putInt("bootstrap", if (config.encryptedBootstrap) 1 else 0)
                putInt("stun", if (config.blockUdpStun) 1 else 0)
                putString("direct", config.direct.name)
            })
        }
        snapshot.retainedConfiguration?.let {
            putString(KEY_RETAINED_MODE, it.mode.name)
            putString(KEY_RELOAD_FAILURE, it.reason)
        }
        if (snapshot.configuredGrantReceipts.isNotEmpty()) putStringArray(KEY_GRANT_RECEIPTS, snapshot.configuredGrantReceipts.toTypedArray())
        if (alwaysOn != null) putBoolean(KEY_ALWAYS_ON, alwaysOn)
        snapshot.ruleStats?.let {
            putLong("ruleStart", it.startedElapsed)
            putInt("firstLocal", it.first)
            putStringArray("localRuleIds", it.ids.toTypedArray())
            putString("localRevision", it.revision)
        }
        putLong("disconnectAt", snapshot.disconnectAt)
        putBoolean("trustedPause", snapshot.trustedPause)
        if (snapshot.connectedSince > 0) putLong(KEY_CONNECTED_SINCE, snapshot.connectedSince)
        if (snapshot.systemManagedSession && snapshot.state != ConnectionState.DISCONNECTED) {
            putBoolean(KEY_SYSTEM_MANAGED_SESSION, true)
        }
        putLockdown(lockdown)
    }

    fun decodeState(bundle: Bundle): VpnRuntimeSnapshot {
        val state = enumValue(bundle.getString(KEY_STATE), ConnectionState.DISCONNECTED)
        val mode = bundle.getString(KEY_RETAINED_MODE)?.let { name -> RoutingMode.entries.firstOrNull { it.name == name } }
        val reason = bundle.getString(KEY_RELOAD_FAILURE)
        val ipMode = bundle.getString(KEY_TUN_IP_MODE)?.let { name -> Ipv6Mode.entries.firstOrNull { it.name == name } }
        return VpnRuntimeSnapshot(
            retainedConfiguration = if (state == ConnectionState.CONNECTED && mode != null && !reason.isNullOrBlank()) {
                RetainedConfiguration(mode, reason)
            } else null,
            state = state,
            message = bundle.getString(KEY_MESSAGE),
            revision = bundle.getLong(KEY_REVISION),
            pathStatus = enumValue(bundle.getString(KEY_PATH), NetworkPathStatus.INACTIVE),
            systemAlwaysOn = bundle.getBoolean(KEY_ALWAYS_ON).takeIf { bundle.containsKey(KEY_ALWAYS_ON) },
            systemManagedSession = state != ConnectionState.DISCONNECTED && bundle.getBoolean(KEY_SYSTEM_MANAGED_SESSION),
            configuredGrantReceipts = bundle.getStringArray(KEY_GRANT_RECEIPTS)?.toSet().orEmpty(),
            installedTunIpMode = ipMode,
            connectedSince = bundle.getLong(KEY_CONNECTED_SINCE),
            disconnectAt = bundle.getLong("disconnectAt"),
            trustedPause = bundle.getBoolean("trustedPause"),
            ruleStats = bundle.getStringArray("localRuleIds")?.let {
                io.weave.client.core.vpn.InstalledRuleStats(bundle.getLong("ruleStart"), bundle.getInt("firstLocal"),
                    it.toList(), bundle.getString("localRevision").orEmpty())
            },
            installedPrivacy = if (state == ConnectionState.CONNECTED && ipMode != null) {
                bundle.getBundle(KEY_PRIVACY)?.decodePrivacy(ipMode)
            } else null,
        )
    }

    // A partial or newer payload must not silently turn into default settings.
    private fun Bundle.decodePrivacy(mode: Ipv6Mode): PrivacyConfiguration? {
        val profile = getString("dns")
        val transport = getString("transport")
        val direct = getString("direct")
        return PrivacyConfiguration(
            dnsProfile = DnsProfile.entries.firstOrNull { it.name == profile } ?: return null,
            dnsTransport = DnsTransport.entries.firstOrNull { it.name == transport } ?: return null,
            encryptedBootstrap = readFlag("bootstrap") ?: return null,
            ipv6Mode = mode,
            blockUdpStun = readFlag("stun") ?: return null,
            direct = DirectExposure.entries.firstOrNull { it.name == direct } ?: return null,
        )
    }

    fun Bundle.putLockdown(value: Boolean?) = putInt(KEY_LOCKDOWN, when (value) {
        null -> -1
        false -> 0
        true -> 1
    })

    fun Bundle.lockdown(): Boolean? = readFlag(KEY_LOCKDOWN)

    private fun Bundle.readFlag(key: String): Boolean? = when (getInt(key, -1)) {
        0 -> false
        1 -> true
        else -> null
    }

    fun encodeRuntime(value: EngineRuntimeSnapshot?): Bundle = Bundle().apply {
        putBoolean(KEY_PRESENT, value != null)
        if (value == null) return@apply
        putString("node", value.nodeName)
        putString("protocol", value.protocol)
        putInt("latency", value.latencyMs ?: -1)
        putLong("up", value.uploadBytesPerSecond)
        putLong("down", value.downloadBytesPerSecond)
        putLong("attributed", value.attributedAppConnections)
        putInt("signal", value.exitSignal.ordinal)
        putString("fallback", value.fallbackToken)
        value.sessionTraffic?.let {
            putLong("sessionUp", it.uploadedBytes)
            putLong("sessionDown", it.downloadedBytes)
        }
    }

    fun decodeRuntime(bundle: Bundle): EngineRuntimeSnapshot? {
        if (!bundle.getBoolean(KEY_PRESENT)) return null
        val up = bundle.getLong("sessionUp", -1L)
        val down = bundle.getLong("sessionDown", -1L)
        return EngineRuntimeSnapshot(
            nodeName = bundle.getString("node").orEmpty(),
            protocol = bundle.getString("protocol").orEmpty(),
            latencyMs = bundle.getInt("latency", -1).takeIf { it >= 0 },
            uploadBytesPerSecond = bundle.getLong("up"),
            downloadBytesPerSecond = bundle.getLong("down"),
            attributedAppConnections = bundle.getLong("attributed"),
            sessionTraffic = if (up >= 0 && down >= 0) SessionTraffic(up, down) else null,
            fallbackToken = bundle.getString("fallback"),
            exitSignal = ExitSignal.entries.getOrElse(bundle.getInt("signal")) { ExitSignal.FINE },
        )
    }

    fun encodeHealth(nodes: List<NodeHealthSnapshot>?): Bundle = Bundle().apply {
        putBoolean(KEY_PRESENT, nodes != null)
        if (nodes == null) return@apply
        // The UI and service come from one installed APK. Avoid a per-row Bundle and the repeated
        // field names it serializes. This reduces (but does not remove) Binder transfer limits.
        val names = arrayOfNulls<String>(nodes.size)
        val protocols = arrayOfNulls<String>(nodes.size)
        val stats = IntArray(nodes.size * HEALTH_COLUMNS)
        nodes.forEachIndexed { index, node ->
            names[index] = node.name
            protocols[index] = node.protocol
            val position = index * HEALTH_COLUMNS
            stats[position] = node.latencyMs ?: -1
            stats[position + 1] = node.samples
            stats[position + 2] = node.successfulSamples
            stats[position + 3] = node.jitterMs ?: -1
            stats[position + 4] = node.packetLossPercent
            stats[position + 5] = node.p95LatencyMs ?: -1
        }
        putStringArray(HEALTH_NAMES, names)
        putStringArray(HEALTH_PROTOCOLS, protocols)
        putIntArray(HEALTH_STATS, stats)
    }

    fun decodeHealth(bundle: Bundle): List<NodeHealthSnapshot>? {
        if (!bundle.getBoolean(KEY_PRESENT)) return null
        val names = bundle.getStringArray(HEALTH_NAMES) ?: return null
        val protocols = bundle.getStringArray(HEALTH_PROTOCOLS) ?: return null
        val stats = bundle.getIntArray(HEALTH_STATS) ?: return null
        if (protocols.size != names.size || stats.size / HEALTH_COLUMNS != names.size ||
            stats.size % HEALTH_COLUMNS != 0
        ) return null
        val result = ArrayList<NodeHealthSnapshot>(names.size)
        for (index in names.indices) {
            val position = index * HEALTH_COLUMNS
            val name: String? = names[index]
            val protocol: String? = protocols[index]
            result.add(NodeHealthSnapshot(
                name = name ?: return null,
                protocol = protocol ?: return null,
                latencyMs = stats[position].takeIf { it >= 0 },
                samples = stats[position + 1],
                successfulSamples = stats[position + 2],
                jitterMs = stats[position + 3].takeIf { it >= 0 },
                packetLossPercent = stats[position + 4],
                p95LatencyMs = stats[position + 5].takeIf { it >= 0 },
            ))
        }
        return result
    }

    fun encodeControls(value: LiveControls?): Bundle = Bundle().apply {
        putBoolean(KEY_PRESENT, value != null)
        if (value == null) return@apply
        val names = value.apps.keys.toTypedArray()
        val rows = names.map(value.apps::getValue)
        putStringArray("packages", names)
        putLongArray("used", LongArray(rows.size) { rows[it].used })
        putLongArray("refused", LongArray(rows.size) { rows[it].refused })
        putBooleanArray("blocked", BooleanArray(rows.size) { rows[it].blocked })
        putBooleanArray("usageKnown", BooleanArray(rows.size) { rows[it].usageKnown })
        putLong("unknown", value.unknown)
        putBoolean("enforced", value.enforced)
    }

    fun decodeControls(bundle: Bundle): LiveControls? {
        if (!bundle.getBoolean(KEY_PRESENT)) return null
        val names = bundle.getStringArray("packages") ?: return null
        val used = bundle.getLongArray("used") ?: return null
        val refused = bundle.getLongArray("refused") ?: return null
        val blocked = bundle.getBooleanArray("blocked") ?: return null
        val known = bundle.getBooleanArray("usageKnown")
        if (used.size != names.size || refused.size != names.size || blocked.size != names.size ||
            bundle.containsKey("usageKnown") && known?.size != names.size) return null
        // A process from the older APK cannot prove the current counter baseline.
        return LiveControls(
            names.indices.associate { names[it] to LiveControl(used[it], blocked[it], refused[it],
                usageKnown = known?.get(it) == true && used[it] >= 0L) },
            bundle.getLong("unknown"), bundle.getBoolean("enforced"),
        )
    }

    /** Contains the hotspot's password, for the join code on a protected window. Never log it. */
    fun encodeHotspot(value: HotspotStatus): Bundle = Bundle().apply {
        putString("stage", value.stage.name)
        putString("problem", value.problem?.name)
        putInt("code", value.code)
        putString("access", value.access.name)
        putLong("upload", value.upload)
        putLong("download", value.download)
        putStringArray("macs", Array(value.devices.size) { value.devices[it].mac })
        putStringArray("names", Array(value.devices.size) { value.devices[it].name })
        putStringArray("addresses", Array(value.devices.size) { value.devices[it].address })
        value.wifi?.let { wifi ->
            putString("ssid", wifi.ssid)
            putString("passphrase", wifi.passphrase)
            putInt("security", wifi.security)
            putStringArray("blocked", wifi.blocked.toTypedArray())
        }
    }

    fun decodeHotspot(bundle: Bundle): HotspotStatus {
        val macs = bundle.getStringArray("macs").orEmpty()
        val names = bundle.getStringArray("names").orEmpty()
        val addresses = bundle.getStringArray("addresses").orEmpty()
        return HotspotStatus(
            stage = enumValue(bundle.getString("stage"), HotspotStage.OFF),
            problem = bundle.getString("problem")?.let { enumValue(it, HotspotProblem.UNSUPPORTED) },
            code = bundle.getInt("code"),
            devices = macs.indices.map { HotspotDevice(macs[it], names.getOrNull(it), addresses.getOrNull(it)) },
            upload = bundle.getLong("upload"),
            download = bundle.getLong("download"),
            wifi = bundle.getString("ssid")?.let {
                HotspotWifi(it, bundle.getString("passphrase"), bundle.getInt("security"), bundle.getStringArray("blocked").orEmpty().toList())
            },
            access = enumValue(bundle.getString("access"), AccessState.NONE),
        )
    }

    // Keep all observations in arrival order without a nested Parcelable per socket.
    fun encodeTrace(entries: List<AppConnectionTrace.Entry>): Bundle = Bundle().apply {
        require(entries.size <= AppConnectionTrace.CAPACITY)
        putIntArray(TRACE_UIDS, IntArray(entries.size) { entries[it].uid })
        putIntArray(TRACE_PROTOCOLS, IntArray(entries.size) { entries[it].protocol })
        putIntArray(TRACE_PORTS, IntArray(entries.size) { entries[it].port })
        putLongArray(TRACE_TIMES, LongArray(entries.size) { entries[it].atMillis })
    }

    fun decodeTrace(bundle: Bundle): List<AppConnectionTrace.Entry>? {
        val uids = bundle.getIntArray(TRACE_UIDS) ?: return null
        val protocols = bundle.getIntArray(TRACE_PROTOCOLS) ?: return null
        val ports = bundle.getIntArray(TRACE_PORTS) ?: return null
        val times = bundle.getLongArray(TRACE_TIMES) ?: return null
        val size = uids.size
        if (size > AppConnectionTrace.CAPACITY ||
            protocols.size != size || ports.size != size || times.size != size
        ) return null
        return List(size) { i ->
            if (uids[i] <= 0 || ports[i] !in 1..65535) return null
            AppConnectionTrace.Entry(uids[i], protocols[i], ports[i], times[i])
        }
    }

    private inline fun <reified T : Enum<T>> enumValue(name: String?, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default
}
