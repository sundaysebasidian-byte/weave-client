package io.weave.client.core.diagnostics

import io.weave.client.core.engine.MihomoConfigAssembler
import io.weave.client.core.vpn.LanProxyAddresses
import io.weave.client.data.LanShareGrantStore
import java.net.InetAddress
import org.json.JSONObject

internal data class SharedDeviceKey(val address: String, val grantUser: String?) {
    val listKey: String get() = "$address/${grantUser.orEmpty()}"
    val grantLabel: String? get() = grantUser?.substringAfter('-')?.substringBefore('-')?.take(8)
}

internal data class SharedDevice(
    val key: SharedDeviceKey,
    val connectionIds: List<String>,
    val uploaded: Long,
    val downloaded: Long,
    val exits: List<String>,
    val uploadComplete: Boolean,
    val downloadComplete: Boolean,
) {
    val address: String get() = key.address
}

internal data class SharedDeviceSnapshot(
    val devices: List<SharedDevice>,
    /** False at the native observation ceiling: an unlisted device may still be connected. */
    val complete: Boolean,
)

internal suspend fun closeSharedDeviceInSnapshot(
    snapshot: SharedDeviceSnapshot,
    key: SharedDeviceKey,
    close: suspend (List<String>) -> Boolean,
): Boolean {
    if (!snapshot.complete) return false
    val ids = snapshot.devices.firstOrNull { it.key == key }?.connectionIds ?: return true
    return close(ids)
}

/** A view of authenticated remote connections on the shared listener. No destination is kept. */
internal object LanShareTopology {
    private const val MAX_CONNECTIONS = 1_000
    private const val MAX_EXITS = 4
    private val deviceOrder = compareBy<SharedDevice> { it.address }.thenBy { it.key.grantUser.orEmpty() }

    fun read(snapshot: JSONObject): List<SharedDevice> = readSnapshot(snapshot).devices

    fun readSnapshot(snapshot: JSONObject): SharedDeviceSnapshot {
        val rows = snapshot.getJSONArray("connections")
        val devices = linkedMapOf<SharedDeviceKey, Device>()
        val ids = hashMapOf<String, SharedDeviceKey>()
        val addresses = HashMap<String, String>()
        // The bundled GET /connections/share stops at 1,000; exactly 1,000 is ambiguous.
        var complete = rows.length() < MAX_CONNECTIONS
        repeat(minOf(rows.length(), MAX_CONNECTIONS)) { index ->
            val row = rows.optJSONObject(index) ?: return@repeat
            val metadata = row.optJSONObject("metadata") ?: return@repeat
            val port = metadata.optInt("inboundPort")
            val user = metadata.opt("inboundUser") as? String ?: return@repeat
            if (user.isBlank() ||
                port != MihomoConfigAssembler.MIXED_PORT && !(port == LanShareGrantStore.PORT && LanShareGrantStore.USER.matches(user))
            ) return@repeat
            val source = metadata.optString("sourceIP")
            val address = addresses.getOrPut(source) {
                privateLiteral(source).orEmpty()
            }.takeIf(String::isNotEmpty) ?: return@repeat
            val id = row.optString("id")
            if (!CoreApi.isConnectionId(id)) return@repeat
            val key = SharedDeviceKey(address, user.takeIf { port == LanShareGrantStore.PORT })
            val prior = ids.putIfAbsent(id, key)
            if (prior != null) {
                if (prior != key) complete = false
                return@repeat
            }
            val device = devices.getOrPut(key) { Device() }
            device.ids.add(id)
            device.upload.include(row.opt("upload"))
            device.download.include(row.opt("download"))
            val exit = row.optJSONArray("chains")?.optString(0).orEmpty().take(120)
            if (exit.isNotBlank() && device.exits.size < MAX_EXITS) device.exits.add(exit)
        }
        val observed = devices.map { (key, device) ->
            SharedDevice(key, device.ids, device.upload.bytes, device.download.bytes, device.exits.toList(),
                complete && device.upload.complete, complete && device.download.complete)
        }.sortedWith(deviceOrder)
        return SharedDeviceSnapshot(observed, complete)
    }

    private fun privateLiteral(value: String): String? {
        if (value.length !in 3..45 || !value.all { it in "0123456789abcdefABCDEF:." } ||
            (':' !in value && value.count { it == '.' } != 3)
        ) return null
        val address = runCatching { InetAddress.getByName(value) }.getOrNull() ?: return null
        return address.hostAddress?.takeIf { LanProxyAddresses.displayable(address) }
    }

    private class Device {
        val ids = mutableListOf<String>()
        val exits = linkedSetOf<String>()
        val upload = ActiveShareByteCounter()
        val download = ActiveShareByteCounter()
    }
}
