package io.weave.client.data

import android.content.Context
import io.weave.client.core.vpn.TrustedWifiId
import io.weave.client.security.AndroidKeystoreSecretBox
import org.json.JSONObject
import java.util.concurrent.CancellationException

internal data class TrustedLanPolicy(val restricted: Boolean, val wifi: TrustedWifiId? = null, val hotspotOnly: Boolean = false)

internal class TrustedLanStore(context: Context, private val forPause: Boolean = false) {
    private val preferences = if (forPause) PAUSE_PREFERENCES else PREFERENCES
    private val aad = if (forPause) "weave.vpn-pause.v1".encodeToByteArray() else AAD
    private val app = context.applicationContext
    private val secrets = AndroidKeystoreSecretBox()

    fun policy(): TrustedLanPolicy = ProfileStorage.access(app) {
        resolveTrustedLanPolicy({ app.crossProcessPreferences(preferences).getString(PIN, null) }) { cipher ->
            val payload = JSONObject(secrets.decrypt(cipher, aad).toString(Charsets.UTF_8))
            decodeTrustedLanPin(
                payload.keys().asSequence().associateWith { payload.opt(it) },
                ProfileStorage.restoreEpoch(app), allowHotspot = !forPause,
            )
        }
    }

    fun pin(id: TrustedWifiId) = ProfileStorage.access(app) {
        val payload = JSONObject()
            .put("epoch", ProfileStorage.restoreEpoch(app))
            .put("ssid", id.ssid)
            .put("bssid", id.bssid)
            .put("security", id.security)
        val cipher = secrets.encrypt(payload.toString().encodeToByteArray(), aad)
        check(app.crossProcessPreferences(preferences).edit().putString(PIN, cipher).commit())
    }

    fun pinHotspot() = ProfileStorage.access(app) {
        check(!forPause) { "Hotspot trust does not authorize VPN pause" }
        val payload = JSONObject().put("epoch", ProfileStorage.restoreEpoch(app)).put("scope", "hotspot")
        val cipher = secrets.encrypt(payload.toString().encodeToByteArray(), aad)
        check(app.crossProcessPreferences(preferences).edit().putString(PIN, cipher).commit())
    }

    fun clear() = ProfileStorage.access(app) {
        check(app.crossProcessPreferences(preferences).edit().remove(PIN).commit())
    }

    companion object {
        const val PREFERENCES = "lan_trust_v1"
        const val PAUSE_PREFERENCES = "vpn_trust_v1"
        private const val PIN = "trusted_wifi"
        private val AAD = "weave.trusted-wifi.v1".encodeToByteArray()
    }
}

/** Only the two exact writer schemas may authorize an authenticated local network. */
internal fun decodeTrustedLanPin(fields: Map<String, Any?>, expectedEpoch: String, allowHotspot: Boolean): TrustedLanPolicy {
    val restricted = TrustedLanPolicy(true)
    if (fields["epoch"] !is String || fields["epoch"] != expectedEpoch) return restricted
    if (fields.keys == setOf("epoch", "scope")) {
        return if (allowHotspot && fields["scope"] == "hotspot") restricted.copy(hotspotOnly = true) else restricted
    }
    if (fields.keys != setOf("epoch", "ssid", "bssid", "security")) return restricted
    val ssid = fields["ssid"] as? String ?: return restricted
    val bssid = fields["bssid"] as? String ?: return restricted
    val security = fields["security"] as? Int ?: return restricted
    return restricted.copy(wifi = TrustedWifiId.from(ssid, bssid, security))
}

/** A truly absent pin is unrestricted; failure to read its record is not proof of absence. */
internal fun resolveTrustedLanPolicy(
    readCipher: () -> String?,
    decode: (String) -> TrustedLanPolicy,
): TrustedLanPolicy {
    val cipher = try {
        readCipher()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return TrustedLanPolicy(true)
    } ?: return TrustedLanPolicy(false)
    return try {
        decode(cipher)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        TrustedLanPolicy(true)
    }
}
