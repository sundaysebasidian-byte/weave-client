package io.weave.client.policy

import android.content.Context
import io.weave.client.data.crossProcessPreferences
import io.weave.client.routing.LocalRouteRuleValidator
import androidx.compose.runtime.Immutable
import io.weave.client.security.AndroidKeystoreSecretBox
import io.weave.client.security.SecretBox
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

enum class PolicyPackIntegrity {
    VERIFIED_HASH,
    VERIFIED_SIGNATURE,
    UNSIGNED_REVIEW,
    INVALID,
}

enum class PolicyRuleType {
    DOMAIN,
    DOMAIN_SUFFIX,
    DOMAIN_KEYWORD,
    IP_CIDR,
    IP_CIDR6,
    PROCESS_NAME,
}

enum class PolicyRuleAction {
    DEFAULT,
    DIRECT,
    REJECT,
}

@Immutable
data class PolicyRule(
    val type: PolicyRuleType,
    val value: String,
    val action: PolicyRuleAction,
)

@Immutable
data class PolicyPack(
    val id: String,
    val name: String,
    val version: Int,
    val description: String,
    val source: String,
    val rules: List<PolicyRule>,
    val sha256: String,
    val integrity: PolicyPackIntegrity,
    val signatureAlgorithm: String? = null,
    val signaturePublicKey: String? = null,
    val signatureValue: String? = null,
    val active: Boolean = false,
) {
    val ruleCount: Int get() = rules.size
}

class PolicyPackException(message: String) : IllegalArgumentException(message)

/**
 * Offline policy pack parser. The hash covers a deterministic canonical payload without the
 * integrity/signature fields. Optional Ed25519 signatures are verified when a pack supplies a
 * valid public key; an unsigned pack is importable but remains visibly review-only.
 */
object PolicyPackCodec {
    private const val FORMAT = "weave-policy/v1"
    private const val MAX_BYTES = 512 * 1024
    private const val MAX_RULES = 4_096
    private const val MAX_NAME = 120
    private const val MAX_DESCRIPTION = 1_024

    fun decode(raw: String, source: String = "local://policy-file"): PolicyPack =
        decode(raw, source, allowLegacyInvalidCidr = false)

    /** A previously installed malformed module remains visible and removable; never re-admit it. */
    internal fun decodeStored(raw: String): PolicyPack =
        decode(raw, "local://stored-policy", allowLegacyInvalidCidr = true)

    private fun decode(raw: String, source: String, allowLegacyInvalidCidr: Boolean): PolicyPack {
        val bytes = raw.toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..MAX_BYTES) { "策略包必须为 1–512 KiB" }
        val json = runCatching { strictPolicyObject(raw) }
            .getOrElse { throw PolicyPackException("策略包不是有效 JSON") }
        val topFields = setOf("format", "id", "name", "version", "description", "rules", "sha256", "signature")
        require(json.keys().asSequence().all(topFields::contains))
        require(listOf("format","id","name","sha256").all { json.opt(it) is String })
        require(!json.has("description") || json.opt("description") is String)
        require(json.opt("version") is Int)
        require(!json.has("signature") || json.opt("signature") is JSONObject)
        if (json.optString("format") != FORMAT) {
            throw PolicyPackException("不支持的策略包格式")
        }
        val id = json.optString("id").trim()
        require(ID.matches(id)) { "策略包 id 无效" }
        val name = json.optString("name").trim()
        require(name.isNotBlank() && name.length <= MAX_NAME) { "策略包名称无效" }
        val version = json.optInt("version", 0)
        require(version in 1..Int.MAX_VALUE) { "策略包版本无效" }
        val description = json.optString("description", "").trim()
        require(description.length <= MAX_DESCRIPTION) { "策略包说明过长" }
        val rulesJson = json.optJSONArray("rules")
            ?: throw PolicyPackException("策略包缺少 rules")
        require(rulesJson.length() in 1..MAX_RULES) { "策略包规则数量必须为 1–$MAX_RULES" }
        val rules = (0 until rulesJson.length()).map { index ->
            val rule = rulesJson.optJSONObject(index)
                ?: throw PolicyPackException("第 ${index + 1} 条规则不是对象")
            require(rule.keys().asSequence().toSet() == setOf("type", "action", "value") &&
                listOf("type", "action", "value").all { rule.opt(it) is String })
            val type = runCatching {
                PolicyRuleType.valueOf(rule.optString("type").trim().uppercase())
            }.getOrElse { throw PolicyPackException("第 ${index + 1} 条规则类型不支持") }
            val action = runCatching {
                PolicyRuleAction.valueOf(rule.optString("action").trim().uppercase())
            }.getOrElse { throw PolicyPackException("第 ${index + 1} 条规则动作不支持") }
            val value = rule.optString("value").trim()
            validateValue(type, value, index, allowLegacyInvalidCidr)
            PolicyRule(type, value, action)
        }
        val canonical = canonicalPayload(id, name, version, description, rules)
        val expectedHash = sha256(canonical.toByteArray(Charsets.UTF_8))
        val declaredHash = json.optString("sha256").trim().lowercase()
        require(HEX_64.matches(declaredHash)) { "策略包缺少有效 SHA-256" }
        if (declaredHash != expectedHash) {
            throw PolicyPackException("策略包 SHA-256 校验失败")
        }
        val signature = json.optJSONObject("signature")
        if (signature != null) require(signature.keys().asSequence().toSet() == setOf("algorithm", "publicKey", "value") &&
            listOf("algorithm", "publicKey", "value").all { signature.opt(it) is String })
        val signatureAlgorithm = signature?.optString("algorithm")?.trim()?.takeIf(String::isNotBlank)
        val integrity = when {
            signature == null -> PolicyPackIntegrity.UNSIGNED_REVIEW
            verifySignature(signature, canonical.toByteArray(Charsets.UTF_8)) ->
                PolicyPackIntegrity.VERIFIED_SIGNATURE
            else -> throw PolicyPackException("策略包签名校验失败")
        }
        return PolicyPack(
            id = id,
            name = name,
            version = version,
            description = description,
            source = source.take(256),
            rules = rules,
            sha256 = expectedHash,
            integrity = integrity,
            signatureAlgorithm = signatureAlgorithm,
            signaturePublicKey = signature?.optString("publicKey")?.takeIf(String::isNotBlank),
            signatureValue = signature?.optString("value")?.takeIf(String::isNotBlank),
        )
    }

    /** Android JSONObject alone accepts duplicate fields and non-JSON tokens. Build one strict tree. */
    private fun strictPolicyObject(raw: String): JSONObject = android.util.JsonReader(raw.reader()).use { reader ->
        reader.isLenient = false
        fun read(depth: Int): Any {
            require(depth <= 4)
            return when (reader.peek()) {
                android.util.JsonToken.BEGIN_OBJECT -> {
                    val result = JSONObject(); reader.beginObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        require(!result.has(key) && result.length() < 8)
                        result.put(key, read(depth + 1))
                    }
                    reader.endObject(); result
                }
                android.util.JsonToken.BEGIN_ARRAY -> {
                    val result = JSONArray(); reader.beginArray()
                    while (reader.hasNext()) {
                        require(result.length() < MAX_RULES)
                        result.put(read(depth + 1))
                    }
                    reader.endArray(); result
                }
                android.util.JsonToken.STRING -> reader.nextString()
                android.util.JsonToken.NUMBER -> reader.nextString().let { literal ->
                    checkNotNull(literal.toIntOrNull()?.takeIf { it.toString() == literal })
                }
                else -> throw PolicyPackException("策略包不是有效 JSON")
            }
        }
        val result = read(0) as JSONObject
        require(reader.peek() == android.util.JsonToken.END_DOCUMENT)
        result
    }

    fun encode(pack: PolicyPack): String {
        val canonical = canonicalPayload(
            pack.id,
            pack.name,
            pack.version,
            pack.description,
            pack.rules,
        )
        val json = JSONObject(canonical)
        json.put("sha256", sha256(canonical.toByteArray(Charsets.UTF_8)))
        if (
            pack.signatureAlgorithm != null &&
            pack.signaturePublicKey != null &&
            pack.signatureValue != null
        ) {
            json.put(
                "signature",
                JSONObject()
                    .put("algorithm", pack.signatureAlgorithm)
                    .put("publicKey", pack.signaturePublicKey)
                    .put("value", pack.signatureValue),
            )
        }
        return json.toString()
    }

    fun canonicalPayload(
        id: String,
        name: String,
        version: Int,
        description: String,
        rules: List<PolicyRule>,
    ): String {
        val json = JSONObject()
            .put("description", description)
            .put("format", FORMAT)
            .put("id", id)
            .put("name", name)
            .put("rules", JSONArray().also { array ->
                rules.forEach { rule ->
                    array.put(
                        JSONObject()
                            .put("action", rule.action.name.lowercase())
                            .put("type", rule.type.name.lowercase())
                            .put("value", rule.value),
                    )
                }
            })
            .put("version", version)
        return json.toString()
    }

    private fun verifySignature(signature: JSONObject, payload: ByteArray): Boolean =
        signature.optString("algorithm") == "Ed25519" &&
            PolicyEd25519.verify(signature.optString("publicKey"), signature.optString("value"), payload)

    private fun validateValue(type: PolicyRuleType, value: String, index: Int, allowLegacyInvalidCidr: Boolean) {
        require(value.isNotBlank() && value.length <= 253) { "第 ${index + 1} 条规则值无效" }
        require(!value.contains('\n') && !value.contains('\r') && !value.contains(',')) {
            "第 ${index + 1} 条规则值包含非法分隔符"
        }
        when (type) {
            PolicyRuleType.DOMAIN,
            PolicyRuleType.DOMAIN_SUFFIX,
            PolicyRuleType.DOMAIN_KEYWORD,
            -> require(DOMAIN.matches(value.removePrefix("."))) { "第 ${index + 1} 条域名无效" }
            PolicyRuleType.IP_CIDR,
            PolicyRuleType.IP_CIDR6,
            -> require(CIDR.matches(value) && (allowLegacyInvalidCidr || validPolicyCidr(value))) {
                "第 ${index + 1} 条 CIDR 无效"
            }
            PolicyRuleType.PROCESS_NAME -> require(PROCESS.matches(value)) { "第 ${index + 1} 条进程名无效" }
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private val ID = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")
    private val HEX_64 = Regex("[0-9a-f]{64}")
    private val DOMAIN = Regex("(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")
    private val CIDR = Regex("(?i)[0-9a-f:.]+/[0-9]{1,3}")
    private val PROCESS = Regex("[A-Za-z0-9_.$-]{1,160}")
}

class PolicyPackStore(
    context: Context,
    private val secretBox: SecretBox = AndroidKeystoreSecretBox(),
) {
    private val appContext = context.applicationContext
    private val preferences get() = appContext.crossProcessPreferences(PREFERENCES_NAME)
    private val directory = File(appContext.noBackupFilesDir, DIRECTORY).apply { mkdirs() }

    internal fun snapshot(): List<PolicyPack> = io.weave.client.data.ProfileStorage.access(appContext) {
        preferences.getStringSet(KEY_IDS, emptySet()).orEmpty().sorted().map(::read)
    }

    fun list(): List<PolicyPack> = io.weave.client.data.ProfileStorage.access(appContext) { preferences.getStringSet(KEY_IDS, emptySet()).orEmpty()
        .mapNotNull { id ->
            runCatching { read(id) }.getOrNull()
        }
        .sortedWith(compareBy<PolicyPack> { !it.active }.thenBy { it.name.lowercase() }) }

    internal fun previewImport(candidate: PolicyPack): PolicyModuleReview = io.weave.client.data.ProfileStorage.access(appContext) {
        requireValidPolicyCidrs(candidate)
        PolicyModuleReview(indexed(candidate.id), candidate, io.weave.client.data.ProfileStorage.restoreEpoch(appContext))
    }

    internal fun applyImport(review: PolicyModuleReview): PolicyPack =
        io.weave.client.data.ProfileStorage.withCurrentEpoch(appContext, review.epoch) {
            check(review.matches(indexed(review.next.id))) { "策略包已变化，请重新预览" }
            save(review.next.copy(active = false))
        }

    private fun indexed(id: String): PolicyPack? =
        if (id in preferences.getStringSet(KEY_IDS, emptySet()).orEmpty()) read(id) else null

    // Backups may recover activation state or install new modules, but cannot replace
    // a device's already pinned publisher or move its version watermark backwards.
    internal fun restore(pack: PolicyPack): PolicyPack = io.weave.client.data.ProfileStorage.access(appContext) {
        requireValidPolicyCidrs(pack)
        val previous = indexed(pack.id)
        if (previous?.integrity == PolicyPackIntegrity.VERIFIED_SIGNATURE) {
            require(pack.integrity == PolicyPackIntegrity.VERIFIED_SIGNATURE &&
                previous.signaturePublicKey != null && pack.signaturePublicKey == previous.signaturePublicKey &&
                (pack.version > previous.version ||
                    (pack.version == previous.version && pack.sha256 == previous.sha256))) {
                "备份不能更改已固定的策略包发布者或版本"
            }
        }
        save(pack)
    }

    private fun currentFile(id: String): File {
        require(ID.matches(id))
        val generation = preferences.getString(key(id, "generation"), null) ?: return File(directory, "$id.enc")
        check(GENERATION.matches(generation))
        return File(directory, "$id.$generation.pack")
    }

    private fun save(pack: PolicyPack): PolicyPack = io.weave.client.data.ProfileStorage.access(appContext) {
        val previous = currentFile(pack.id)
        val generation = java.util.UUID.randomUUID().toString()
        val candidate = File(directory, "${pack.id}.$generation.pack")
        val encrypted = secretBox.encrypt(PolicyPackCodec.encode(pack).toByteArray(Charsets.UTF_8), pack.id.toByteArray(Charsets.UTF_8))
        // This file is private and unreachable until the generation, active bit and ID commit together.
        java.io.FileOutputStream(candidate).use { out ->
            out.write(encrypted.toByteArray(Charsets.UTF_8)); out.fd.sync()
        }
        val fd = android.system.Os.open(directory.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        try {
            check(android.system.OsConstants.S_ISDIR(android.system.Os.fstat(fd).st_mode))
            android.system.Os.fsync(fd)
        } finally {
            android.system.Os.close(fd)
        }
        val snapshot = preferences
        val ids = snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty() + pack.id
        check(snapshot.edit().putStringSet(KEY_IDS, ids).putString(key(pack.id, "generation"), generation)
            .putBoolean(key(pack.id, ACTIVE), pack.active).commit())
        previous.delete()
        cleanOrphans(pack.id, candidate)
        pack
    }

    private fun cleanOrphans(id: String, active: File?) {
        directory.listFiles().orEmpty().filter { file ->
            file != active && file.name.startsWith("$id.") && file.name.endsWith(".pack") &&
                GENERATION.matches(file.name.removePrefix("$id.").removeSuffix(".pack"))
        }.forEach(File::delete)
    }

    fun read(id: String): PolicyPack = io.weave.client.data.ProfileStorage.access(appContext) {
        require(ID.matches(id)) { "策略包 id 无效" }
        require(id in preferences.getStringSet(KEY_IDS, emptySet()).orEmpty()) { "策略包不存在" }
        val encrypted = currentFile(id).takeIf(File::isFile)
            ?: throw PolicyPackException("策略包不存在")
        val raw = secretBox.decrypt(
            encrypted.readText(Charsets.UTF_8),
            id.toByteArray(Charsets.UTF_8),
        ).toString(Charsets.UTF_8)
        return@access PolicyPackCodec.decodeStored(raw).copy(
            active = preferences.getBoolean(key(id, ACTIVE), false),
        )
    }

    fun setActive(id: String, active: Boolean): PolicyPack = io.weave.client.data.ProfileStorage.access(appContext) {
        val pack = read(id)
        if (active) requireValidPolicyCidrs(pack)
        check(preferences.edit().putBoolean(key(id, ACTIVE), active).commit())
        return@access pack.copy(active = active)
    }

    fun delete(id: String) = io.weave.client.data.ProfileStorage.access(appContext) {
        read(id)
        val file = currentFile(id)
        val snapshot = preferences
        val ids = snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty() - id
        check(snapshot.edit().putStringSet(KEY_IDS, ids).remove(key(id, ACTIVE)).remove(key(id, "generation")).commit())
        file.delete()
        cleanOrphans(id, null)
    }

    fun active(): List<PolicyPack> = list().filter(PolicyPack::active)

    private fun key(id: String, field: String) = "policy.$id.$field"

    private companion object {
        val GENERATION = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        const val PREFERENCES_NAME = "offline_policy_packs_v1"
        const val DIRECTORY = "offline-policies"
        const val KEY_IDS = "policy.ids"
        const val ACTIVE = "active"
        val ID = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")
    }
}

/** Mihomo accepts both spellings as aliases; validate the numeric address and prefix without DNS.
 * Do not normalize text: that would change the canonical signed payload. */
private fun validPolicyCidr(value: String): Boolean =
    LocalRouteRuleValidator.parseIpv4Cidr(value) != null || LocalRouteRuleValidator.parseIpv6Cidr(value) != null

internal fun requireValidPolicyCidrs(pack: PolicyPack) {
    for ((index, rule) in pack.rules.withIndex()) {
        if (rule.type == PolicyRuleType.IP_CIDR || rule.type == PolicyRuleType.IP_CIDR6) {
            require(validPolicyCidr(rule.value)) { "第 ${index + 1} 条 CIDR 无效" }
        }
    }
}

object PolicyPackCompiler {
    fun compile(packs: List<PolicyPack>): List<String> = packs.asSequence()
        .filter { it.active }
        .onEach(::requireValidPolicyCidrs)
        .sortedBy { it.id }
        .flatMap { it.rules.asSequence() }
        // Type and action tokens are unique; escaping commas and backslashes is reversible.
        .distinct()
        .map { rule -> "${rule.type.mihomoName()},${escape(rule.value)},${rule.action.mihomoName()}" }
        .toList()

    private fun PolicyRuleType.mihomoName(): String = when (this) {
        PolicyRuleType.DOMAIN -> "DOMAIN"
        PolicyRuleType.DOMAIN_SUFFIX -> "DOMAIN-SUFFIX"
        PolicyRuleType.DOMAIN_KEYWORD -> "DOMAIN-KEYWORD"
        PolicyRuleType.IP_CIDR -> "IP-CIDR"
        PolicyRuleType.IP_CIDR6 -> "IP-CIDR6"
        PolicyRuleType.PROCESS_NAME -> "PROCESS-NAME"
    }

    private fun PolicyRuleAction.mihomoName(): String = when (this) {
        PolicyRuleAction.DEFAULT -> "DEFAULT"
        PolicyRuleAction.DIRECT -> "DIRECT"
        PolicyRuleAction.REJECT -> "REJECT"
    }

    private fun escape(value: String): String = value.replace("\\", "\\\\").replace(",", "\\,")
}
