package io.weave.client.data

import android.content.Context
import io.weave.client.core.vpn.TrustedWifiId
import io.weave.client.security.AndroidKeystoreSecretBox
import org.json.JSONObject
import java.util.concurrent.CancellationException

internal data class TrustedLanPolicy(val restricted: Boolean, val wifi: TrustedWifiId? = null, val hotspotOnly: Boolean = false)

internal class TrustedLanStore(context: Context, forPause: Boolean = false) {
    private val preferences = if (forPause) PAUSE_PREFERENCES else PREFERENCES
    private val aad = if (forPause) "weave.vpn-pause.v1".encodeToByteArray() else AAD
    private val app = context.applicationContext
    private val secrets = AndroidKeystoreSecretBox()

    fun policy(): TrustedLanPolicy = ProfileStorage.access(app) {
        resolveTrustedLanPolicy({ app.crossProcessPreferences(preferences).getString(PIN, null) }) { cipher ->
            val payload = JSONObject(secrets.decrypt(cipher, aad).toString(Charsets.UTF_8))
            when {
                payload.getString("epoch") != ProfileStorage.restoreEpoch(app) -> TrustedLanPolicy(true)
                payload.optString("scope") == "hotspot" -> TrustedLanPolicy(true, hotspotOnly = true)
                else -> TrustedLanPolicy(true, TrustedWifiId.from(payload.getString("ssid"), payload.getString("bssid"), payload.getInt("security")))
            }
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
    return runCatching { decode(cipher) }.getOrDefault(TrustedLanPolicy(true))
}
