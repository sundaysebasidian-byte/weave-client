package io.weave.client.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import io.weave.client.routing.NodeRef
import io.weave.client.security.AndroidKeystoreSecretBox
import io.weave.client.security.SecretBox
import java.security.SecureRandom
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class LanShareGrant(
    val user: String,
    val password: String,
    val node: NodeRef?,
    val expiresAtMs: Long,
    val maxBytesPerSec: Int,
    val groupId: String? = null,
    val label: String = "",
    /** Non-null grants belong only to the named endpoint of the personal-hotspot mode. */
    val hotspotAddress: String? = null,
)

internal class LanShareGrantStore(
    context: Context,
    private val secrets: SecretBox = AndroidKeystoreSecretBox(),
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val boot: () -> Int = {
        Settings.Global.getInt(context.applicationContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
    },
) {
    private val app = context.applicationContext
    private val random = SecureRandom()
    private val preferences get() = app.crossProcessPreferences(PREFERENCES)

    fun active(): List<LanShareGrant> = ProfileStorage.access(app) { load() }

    fun create(node: NodeRef?, durationMs: Long, bytesPerSec: Int, groupId: String? = null, label: String = "", hotspotAddress: String? = null): LanShareGrant = ProfileStorage.access(app) {
        val name = requireNotNull(GrantDisplayName.normalize(label))
        require(node == null || groupId == null)
        require(groupId == null || UUID.fromString(groupId).toString() == groupId)
        require(durationMs in 1_000L..MAX_DURATION_MS)
        require(bytesPerSec in 1024..20 * 1024 * 1024)
        val bootId = boot()
        check(bootId >= 0)
        val current = load(bootId)
        check(current.size < MAX_GRANTS)
        val expiry = now() + durationMs
        val token = UUID.randomUUID().toString().replace("-", "")
        val user = "weavepeer-$token-$expiry-$bytesPerSec"
        val password = buildString {
            repeat(24) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        }
        LanShareGrant(user, password, node, expiry, bytesPerSec, groupId, name, hotspotAddress).also { save(bootId, current + it) }
    }

    /** Local metadata-only change; revoked, expired or previous-boot grants cannot be revived. */
    fun rename(user: String, label: String): Boolean = ProfileStorage.access(app) {
        val name = requireNotNull(GrantDisplayName.normalize(label))
        val bootId = boot()
        if (bootId < 0) return@access false
        val current = load(bootId)
        val grant = current.firstOrNull { it.user == user } ?: return@access false
        if (grant.label != name) save(bootId, current.map { if (it.user == user) it.copy(label = name) else it })
        true
    }

    fun activeLabels(): Map<String, String> = active().filter { it.label.isNotEmpty() }.associate { it.user to it.label }

    fun remove(user: String): Unit = ProfileStorage.access(app) {
        val bootId = boot()
        if (bootId >= 0) save(bootId, load(bootId).filterNot { it.user == user })
    }

    private fun load(version: Int = boot()): List<LanShareGrant> {
        val ciphertext = activeGrantPayload(version, { preferences }) { ProfileStorage.restoreEpoch(app) }
            ?: return emptyList()
        val value = JSONArray(secrets.decrypt(ciphertext, AAD).toString(Charsets.UTF_8))
        require(value.length() <= MAX_GRANTS)
        val elapsed = now()
        return (0 until value.length()).mapNotNull { i ->
            val item = value.getJSONObject(i)
            val user = item.getString("u")
            val matches = USER.matchEntire(user) ?: return@mapNotNull null
            val expiry = matches.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val rate = matches.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            if (expiry <= elapsed || expiry - elapsed > MAX_DURATION_MS || rate !in 1024..20 * 1024 * 1024) return@mapNotNull null
            val password = item.getString("p")
            require(password.length == 24 && password.all { it in ALPHABET })
            val scope = decodeGrantScope(item.opt("n"), item.opt("g"), item.opt("hotspot"), JSONObject.NULL) { raw ->
                (raw as? JSONObject)?.let { target ->
                    val provider = target.opt("s") as? String
                    val id = target.opt("i") as? String
                    if (provider != null && id != null) NodeRef(provider, id) else null
                }
            }
            LanShareGrant(user, password, scope.node, expiry, rate, scope.groupId,
                (item.opt("label") as? String)?.let(GrantDisplayName::normalize).orEmpty(), scope.hotspotAddress)
        }
    }

    private fun save(bootId: Int, grants: List<LanShareGrant>) {
        val payload = JSONArray().apply {
            for (grant in grants) {
                val node = grant.node?.let { JSONObject().put("s", it.subscriptionId).put("i", it.nodeId) }
                put(JSONObject().put("u", grant.user).put("p", grant.password).put("n", node ?: JSONObject.NULL)
                    .put("g", grant.groupId ?: JSONObject.NULL).apply { if (grant.label.isNotEmpty()) put("label", grant.label); grant.hotspotAddress?.let { put("hotspot", it) } })
            }
        }
        val encrypted = secrets.encrypt(payload.toString().toByteArray(Charsets.UTF_8), AAD)
        check(preferences.edit().putInt(BOOT_KEY, bootId).putString(EPOCH_KEY, ProfileStorage.restoreEpoch(app))
            .putString(CREDENTIALS_KEY, encrypted).commit())
    }

    companion object {
        internal fun activeGrantPayload(boot: Int, acquire: () -> SharedPreferences, epoch: () -> String): String? {
            if (boot < 0) return null
            val snapshot = acquire()
            if (snapshot.getInt(BOOT_KEY, -1) != boot || snapshot.getString(EPOCH_KEY, null) != epoch()) return null
            return snapshot.getString(CREDENTIALS_KEY, null)
        }

        const val PREFERENCES = "lan_share_grants_v1"
        const val PORT = 7891
        /** The core enforces the same lifetime, see `internal/weaveshare` in the core patch. */
        const val MAX_DURATION_MS = 7 * 24 * 3_600_000L
        const val MAX_GRANTS = 32
        private const val CREDENTIALS_KEY = "active"
        private const val BOOT_KEY = "boot"
        private const val EPOCH_KEY = "profile"
        private const val ALPHABET = "0123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        private val AAD = "weave.lan-share.grants.v1".toByteArray(Charsets.UTF_8)
        val USER = Regex("weavepeer-[0-9a-f]{32}-([0-9]{1,16})-([0-9]{1,8})")
    }
}
