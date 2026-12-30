package io.weave.client.routing

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.compose.runtime.Immutable
import io.weave.client.lowerHex
import io.weave.client.security.AndroidKeystoreSecretBox
import io.weave.client.security.SecretBox
import io.weave.client.subscription.ClashYamlCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import io.weave.client.subscription.SafeSubscriptionFetcher
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

enum class RuleSetBehavior(val label: String, val mihomo: String) {
    DOMAIN("域名列表", "domain"),
    IPCIDR("IP 网段列表", "ipcidr"),
    CLASSICAL("经典规则", "classical"),
}

@Immutable
data class RemoteRuleSet(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** HTTPS source. Kept encrypted: rule-set URLs can embed access tokens. */
    val url: String,
    val behavior: RuleSetBehavior,
    val action: LocalRuleAction,
    val enabled: Boolean = true,
    val sha256: String? = null,
    val entryCount: Int = 0,
    val updatedAtMillis: Long? = null,
    val revision: String? = null,
    val signedTrust: SignedRuleTrust? = null,
    val autoRefresh: Boolean = false,
    val activeVerifiedVersion: Long? = null,
    val previousVerifiedVersion: Long? = null,
    /** Expiry of the selected verified payload, not the independent anti-rollback watermark. */
    val activeVerifiedExpiresAt: Long? = null,
)

class RuleSetException(message: String) : IllegalArgumentException(message)

/**
 * Parses text (`one entry per line`) or YAML (`payload:`) rule lists and validates every entry.
 * Anything Weave cannot validate is rejected instead of being passed to the core.
 */
object RuleSetParser {
    const val MAX_ENTRIES_PER_SET = 100_000
    const val MAX_TOTAL_ENTRIES = 200_000
    const val MAX_SETS = 32
    private const val MAX_ENTRY_LENGTH = 300

    private val CLASSICAL_TYPES = setOf(
        "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "IP-CIDR", "IP-CIDR6", "DST-PORT",
        "PROCESS-NAME", "GEOSITE", "GEOIP", "IP-ASN",
    )
    private val NO_RESOLVE_TYPES = setOf("IP-CIDR", "IP-CIDR6", "GEOIP", "IP-ASN")
    private val YAML_PAYLOAD = Regex("""(?:^|[,{])[ \t]*(?:payload|'payload'|"payload")[ \t]*:""")

    fun parse(body: String, behavior: RuleSetBehavior): List<String> {
        val trimmed = body.trimStart('\uFEFF')
        fun hasYamlPayload() = trimmed.contains("payload") &&
            trimmed.lineSequence().map(String::trimStart)
                .filterNot { it.startsWith('#') || it.startsWith("//") }
                .any { line -> line.contains("payload") && YAML_PAYLOAD.containsMatchIn(line) }
        val raw = PlainRulePayload.read(trimmed) ?: if (hasYamlPayload()) {
            val root = runCatching { ClashYamlCodec.read(trimmed) }
                .getOrElse { throw RuleSetException("规则集 YAML 格式无效") }
            (root["payload"] as? List<*>)?.map { it?.toString().orEmpty() }
                ?: throw RuleSetException("规则集缺少 payload 列表")
        } else {
            null
        }
        val estimatedCapacity = if (raw != null) {
            minOf(MAX_ENTRIES_PER_SET, raw.size).coerceAtLeast(16)
        } else {
            minOf(MAX_ENTRIES_PER_SET, (trimmed.length / 20).coerceAtLeast(16))
        }
        val seen = LinkedHashSet<String>(estimatedCapacity)
        fun acceptCleaned(cleaned: String) {
            if (cleaned.isEmpty() || cleaned[0] == '#' || (cleaned.length >= 2 && cleaned[0] == '/' && cleaned[1] == '/')) return
            val normalized = normalize(cleaned, behavior)
            if (seen.add(normalized) && seen.size > MAX_ENTRIES_PER_SET) {
                throw RuleSetException("规则集条目超过 $MAX_ENTRIES_PER_SET 条上限")
            }
        }
        if (raw != null) {
            for (line in raw) acceptCleaned(line.trim().trim('\'', '"'))
        } else {
            var start = 0
            val len = trimmed.length
            while (start <= len) {
                var end = start
                while (end < len && trimmed[end] != '\n' && trimmed[end] != '\r') end++
                var s = start
                var e = end
                while (s < e && trimmed[s].isWhitespace()) s++
                while (e > s && trimmed[e - 1].isWhitespace()) e--
                while (s < e && (trimmed[s] == '\'' || trimmed[s] == '"')) s++
                while (e > s && (trimmed[e - 1] == '\'' || trimmed[e - 1] == '"')) e--
                if (s < e) {
                    val first = trimmed[s]
                    if (first != '#' && !(first == '/' && s + 1 < e && trimmed[s + 1] == '/')) {
                        acceptCleaned(trimmed.substring(s, e))
                    }
                }
                if (end == len) break
                start = end + if (trimmed[end] == '\r' && end + 1 < len && trimmed[end + 1] == '\n') 2 else 1
            }
        }
        if (seen.isEmpty()) throw RuleSetException("规则集没有有效条目")
        return ArrayList(seen)
    }

    private fun normalize(entry: String, behavior: RuleSetBehavior): String {
        if (entry.length > MAX_ENTRY_LENGTH || hasControlChar(entry)) throw invalid()
        return when (behavior) {
            RuleSetBehavior.DOMAIN -> {
                if (!isValidDomain(entry, allowPrefix = true)) throw invalid()
                lowercaseAscii(entry)
            }
            RuleSetBehavior.IPCIDR -> entry.also { if (!validCidr(it)) throw invalid() }
            RuleSetBehavior.CLASSICAL -> classical(entry)
        }
    }

    private fun hasControlChar(value: String): Boolean {
        for (i in 0 until value.length) {
            if (value[i].isISOControl()) return true
        }
        return false
    }

    private fun lowercaseAscii(value: String): String {
        for (i in 0 until value.length) {
            if (value[i] in 'A'..'Z') return value.lowercase(java.util.Locale.ROOT)
        }
        return value
    }

    /** Exact zero-backtracking equivalent of DOMAIN / CLASSICAL_DOMAIN regexes. */
    private fun isValidDomain(value: String, allowPrefix: Boolean): Boolean {
        val len = value.length
        if (len == 0) return false
        var pos = 0
        if (allowPrefix) {
            if (len >= 2 && (value[0] == '+' || value[0] == '*') && value[1] == '.') {
                pos = 2
            } else if (value[0] == '.') {
                pos = 1
            }
        }
        if (pos >= len) return false
        var labelStart = pos
        while (pos <= len) {
            val endOfLabel = pos == len || value[pos] == '.'
            if (endOfLabel) {
                val labelLen = pos - labelStart
                if (labelLen !in 1..63) return false
                if (!isDomainEdgeChar(value[labelStart]) || !isDomainEdgeChar(value[pos - 1])) return false
                if (pos == len) return true
                labelStart = pos + 1
            } else {
                val c = value[pos]
                if (!isDomainEdgeChar(c) && c != '-') return false
            }
            pos++
        }
        return false
    }

    private fun isDomainEdgeChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

    private fun isValidAsn(value: String): Boolean {
        val len = value.length
        if (len !in 1..10) return false
        if (len > 1 && value[0] == '0') return false
        for (i in 0 until len) {
            if (value[i] !in '0'..'9') return false
        }
        val parsed = value.toLongOrNull() ?: return false
        return parsed in 0..4_294_967_295
    }

    private fun isValidToken(value: String): Boolean {
        val len = value.length
        if (len !in 1..128) return false
        for (i in 0 until len) {
            val c = value[i]
            val ok = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                c == '_' || c == '.' || c == '@' || c == '!' || c == '+' || c == '-'
            if (!ok) return false
        }
        return true
    }

    private fun classical(entry: String): String {
        val firstComma = entry.indexOf(',')
        if (firstComma < 0) throw invalid()
        val secondComma = entry.indexOf(',', firstComma + 1)
        if (secondComma >= 0 && entry.indexOf(',', secondComma + 1) >= 0) throw invalid()
        // Direct prefix dispatch: unlike scanning CLASSICAL_TYPES, a noncanonical
        // lower-case or whitespace-prefixed row immediately uses the old normalizer.
        val expectedType = when (entry[0]) {
            'D' -> when (firstComma) {
                6 -> "DOMAIN"
                8 -> "DST-PORT"
                13 -> "DOMAIN-SUFFIX"
                14 -> "DOMAIN-KEYWORD"
                else -> null
            }
            'I' -> when (firstComma) {
                6 -> "IP-ASN"
                7 -> "IP-CIDR"
                8 -> "IP-CIDR6"
                else -> null
            }
            'G' -> when (firstComma) {
                5 -> "GEOIP"
                7 -> "GEOSITE"
                else -> null
            }
            'P' -> "PROCESS-NAME".takeIf { firstComma == 12 }
            else -> null
        }
        val canonicalType = expectedType?.takeIf { entry.regionMatches(0, it, 0, firstComma) }
        val type = canonicalType ?: entry.substring(0, firstComma).trim().uppercase(java.util.Locale.ROOT)
        if (type !in CLASSICAL_TYPES) throw invalid()
        val valueEnd = if (secondComma < 0) entry.length else secondComma
        val value = entry.substring(firstComma + 1, valueEnd).trim()
        val option = if (secondComma < 0) null else entry.substring(secondComma + 1).trim()
        if (option != null && (option != "no-resolve" || type !in NO_RESOLVE_TYPES)) {
            throw invalid()
        }
        val valid = when (type) {
            "DOMAIN", "DOMAIN-SUFFIX" -> isValidDomain(value, allowPrefix = false)
            "IP-CIDR" -> LocalRouteRuleValidator.parseIpv4Cidr(value) != null
            "IP-CIDR6" -> LocalRouteRuleValidator.parseIpv6Cidr(value) != null
            "DST-PORT" -> validPort(value)
            "IP-ASN" -> isValidAsn(value)
            else -> isValidToken(value)
        }
        if (!valid) throw invalid()
        // Canonical publisher rows already have the exact normalized type and field
        // boundaries. Keep that immutable string after the same full validation.
        if (canonicalType != null && value.length == valueEnd - firstComma - 1 &&
            (option == null || option.length == entry.length - secondComma - 1)) return entry
        return if (option == null) "$type,$value" else "$type,$value,$option"
    }

    private fun validPort(value: String): Boolean {
        val len = value.length
        if (len !in 1..11) return false
        val dash = value.indexOf('-')
        if (dash < 0) {
            if (len > 5) return false
            for (i in 0 until len) if (value[i] !in '0'..'9') return false
            return value.toIntOrNull()?.let { it in 0..65535 } == true
        }
        if (dash !in 1..5 || len - dash - 1 !in 1..5) return false
        for (i in 0 until dash) if (value[i] !in '0'..'9') return false
        for (i in dash + 1 until len) if (value[i] !in '0'..'9') return false
        val start = value.substring(0, dash).toIntOrNull() ?: return false
        val end = value.substring(dash + 1).toIntOrNull() ?: return false
        return start in 0..65535 && end in 0..65535 && start <= end
    }

    private fun validCidr(value: String): Boolean =
        LocalRouteRuleValidator.parseIpv4Cidr(value) != null ||
            LocalRouteRuleValidator.parseIpv6Cidr(value) != null

    private fun invalid() = RuleSetException("规则集包含无法校验的条目，已拒绝导入")

    internal fun sha256Bytes(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).lowerHex()

    fun sha256(entries: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val newline = byteArrayOf('\n'.code.toByte())
        entries.forEachIndexed { index, entry ->
            if (index > 0) digest.update(newline)
            digest.update(entry.toByteArray(Charsets.UTF_8))
        }
        return digest.digest().lowerHex()
    }
}

object RuleSetCompiler {
    fun providerName(set: RemoteRuleSet) = "weave_rs_${set.id.filter(Char::isLetterOrDigit).take(32)}"

    /** `rule-providers:` block with inline payloads, or empty when nothing is enabled. */
    fun providers(sets: List<Pair<RemoteRuleSet, List<String>>>, quote: (String) -> String): String {
        val active = sets.filter { it.first.enabled && it.second.isNotEmpty() }
        if (active.isEmpty()) return ""
        // Sized once: growing towards several megabytes copies the text over and over.
        return StringBuilder(active.sumOf { (_, entries) -> 200 + entries.sumOf { it.length + 11 } })
            .apply { appendProviders(active, quote) }.toString()
    }

    private fun StringBuilder.appendProviders(active: List<Pair<RemoteRuleSet, List<String>>>, quote: (String) -> String) {
        appendLine("rule-providers:")
        active.forEach { (set, entries) ->
            appendLine("  ${quote(providerName(set))}:")
            appendLine("    type: inline")
            appendLine("    behavior: ${set.behavior.mihomo}")
            appendLine("    payload:")
            entries.forEach { entry ->
                append("      - ")
                // Validated entries are plain ASCII, so quoting them needs no escape and no copy.
                if (entry.all { it in ' '..'~' && it != '"' && it != '\\' }) append('"').append(entry).append('"')
                else append(quote(entry))
                append('\n')
            }
        }
    }

    fun rules(sets: List<Pair<RemoteRuleSet, List<String>>>): List<String> = sets
        .filter { it.first.enabled && it.second.isNotEmpty() }
        .map { (set, _) ->
            val action = when (set.action) {
                LocalRuleAction.DEFAULT -> "DEFAULT"
                LocalRuleAction.DIRECT -> "DIRECT"
                LocalRuleAction.REJECT -> "REJECT"
            }
            // IP lists match the connection's IP only; never trigger a DNS lookup for them.
            val suffix = if (set.behavior == RuleSetBehavior.IPCIDR) ",no-resolve" else ""
            "RULE-SET,${providerName(set)},$action$suffix"
        }
}

/** A locked index transaction publishes an immutable encrypted payload generation. */
class RemoteRuleSetStore(
    context: Context,
    private val secretBox: SecretBox = AndroidKeystoreSecretBox(),
    private val fetcher: SafeSubscriptionFetcher = SafeSubscriptionFetcher(
        resolver = io.weave.client.subscription.SubscriptionDNSResolver.forContext(context)::resolve,
    ),
) {
    private val appContext = context.applicationContext
    private val directory = File(context.applicationContext.noBackupFilesDir, DIRECTORY)
    private val index = File(directory, INDEX_FILE)
    private data class History(val generation: String, val version: Long, val expiry: Long, val digest: String, val count: Int)
    private class Record(val set: RemoteRuleSet, val generation: String?, val history: History? = null,
        val activeExpiry: Long? = set.signedTrust?.expiresAt) {
        fun archive(): History? {
            if (generation == null || set.activeVerifiedVersion == null || activeExpiry == null || set.sha256 == null) return null
            return History(generation, set.activeVerifiedVersion, activeExpiry, set.sha256, set.entryCount)
        }
    }

    private fun <T> locked(block: () -> T): T = io.weave.client.data.ProfileStorage.access(appContext) { synchronized(STORE_LOCK) {
        try {
            check(directory.isDirectory || directory.mkdirs())
            RandomAccessFile(File(directory, "store.lock"), "rw").use { file ->
                file.channel.lock().use { block() }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: RuleSetException) {
            throw error
        } catch (_: Exception) {
            // Neither ciphertext, decrypted URLs nor filesystem paths belong in UI diagnostics.
            throw RuleSetException("规则集无法读取或保存；原数据已保留，请重试或从备份恢复")
        }
    } }

    fun list(): List<RemoteRuleSet> = locked { readIndex().map { it.set } }

    /** A damaged enabled set must block config generation, never silently change routing. */
    fun active(): List<Pair<RemoteRuleSet, List<String>>> = locked {
        readIndex().filter { it.set.enabled }.map { it.set to readEntries(it) }
    }

    /** One consistent snapshot for encrypted backup export, including disabled sets. */
    fun snapshot(): List<Pair<RemoteRuleSet, List<String>>> = locked {
        readIndex().map { it.set to readEntries(it) }
    }

    suspend fun refresh(candidate: RemoteRuleSet): RemoteRuleSet = refresh(candidate, null, rotate = false)

    internal fun scheduledSets(now: Long): List<RemoteRuleSet> = list().filter { it.signedUpdateDue(now) }

    internal suspend fun refreshScheduled(candidate: RemoteRuleSet, now: Long): RemoteRuleSet =
        refresh(candidate, now, rotate = false)

    /** Explicit UI-only rotation. Ordinary refresh and all scheduled paths cannot change trust. */
    internal suspend fun rotatePublisher(candidate: RemoteRuleSet): RemoteRuleSet =
        refresh(candidate, null, rotate = true)

    private suspend fun refresh(candidate: RemoteRuleSet, scheduledAt: Long?, rotate: Boolean): RemoteRuleSet {
        val normalized = normalize(candidate)
        val original = locked {
            val records = readIndex()
            val original = records.find { it.set.id == candidate.id }
            if (original?.set?.revision != candidate.revision) throw stale()
            if (scheduledAt != null && original?.set?.signedUpdateDue(scheduledAt) != true) throw stale()
            if (rotate) {
                val old = original?.set ?: throw stale()
                if (old.signedTrust == null || normalized.signedTrust == null ||
                    old.signedTrust.publicKey == normalized.signedTrust.publicKey ||
                    old.url != normalized.url || old.behavior != normalized.behavior) throw stale()
            } else original?.let { SignedRuleFeed.requireSamePublisher(it.set, normalized) }
            if (original == null && records.size >= RuleSetParser.MAX_SETS) throw tooMany()
            original
        }
        val trust = if (rotate) checkNotNull(normalized.signedTrust).copy(
            version = checkNotNull(original?.set?.signedTrust).version, expiresAt = 0,
        ) else original?.set?.signedTrust ?: normalized.signedTrust?.copy(version = 0, expiresAt = 0)
        val body = fetcher.fetch(normalized.url, adaptMainSubscription = false, allowRedirects = trust == null).body
        val verified = trust?.let {
            SignedRuleFeed.verify(body, it, normalized.url, normalized.behavior.name, System.currentTimeMillis() / 1000)
        }
        val entries = RuleSetParser.parse(verified?.body ?: body, normalized.behavior)
        val next = normalized.copy(autoRefresh = !rotate && original?.set?.autoRefresh == true && normalized.enabled, signedTrust = verified?.let {
            checkNotNull(trust).copy(version = it.version, expiresAt = it.expiresAt)
        })
        val coroutine = currentCoroutineContext()
        return locked {
            coroutine.ensureActive()
            val records = readIndex()
            if (records.find { it.set.id == candidate.id }?.set?.revision != original?.set?.revision) throw stale()
            if (scheduledAt != null) {
                val current = records.find { it.set.id == candidate.id }?.set ?: throw stale()
                if (!current.signedUpdateDue(scheduledAt)) throw stale()
            }
            if (verified != null && verified.expiresAt <= System.currentTimeMillis() / 1000) throw stale()
            commit(records, next, entries)
        }
    }

    fun entries(id: String): List<String> = locked {
        readEntries(readIndex().find { it.set.id == id } ?: throw RuleSetException("规则集已不存在"))
    }

    fun restore(candidate: RemoteRuleSet, entries: List<String>): RemoteRuleSet {
        val normalized = normalize(candidate)
        val validated = RuleSetParser.parse(entries.joinToString("\n"), normalized.behavior)
        return locked {
            val records = readIndex()
            // Portable backups cannot establish trust or lower an existing device's watermark.
            if (normalized.autoRefresh || normalized.signedTrust != null || records.any { it.set.id.equals(normalized.id, true) && it.set.signedTrust != null }) {
                throw RuleSetException("不能更改已固定的规则集发布者")
            }
            commit(records, normalized, validated)
        }
    }

    fun setEnabled(id: String, enabled: Boolean) = locked {
        val records = readIndex()
        val current = records.find { it.set.id == id } ?: throw RuleSetException("规则集已不存在")
        if (current.set.enabled == enabled) return@locked
        if (enabled) readEntries(current)
        val next = records.map {
            if (it === current) Record(it.set.copy(enabled = enabled, autoRefresh = enabled && it.set.autoRefresh,
                revision = generation()), it.generation, it.history, it.activeExpiry) else it
        }
        validateLimits(next)
        saveIndex(next)
        finishCommit()
    }

    internal fun setAutoRefresh(id: String, enabled: Boolean) = locked {
        val records = readIndex()
        val current = records.find { it.set.id == id } ?: throw stale()
        if (current.set.autoRefresh == enabled) return@locked
        if (enabled && !current.set.supportsScheduledVerification) throw stale()
        val next = records.map { if (it === current)
            Record(it.set.copy(autoRefresh = enabled, revision = generation()), it.generation, it.history, it.activeExpiry)
            else it }
        saveIndex(next)
        finishCommit()
    }

    fun delete(id: String) = locked {
        val records = readIndex()
        val current = records.find { it.set.id == id } ?: return@locked
        saveIndex(records.filterNot { it === current })
        finishCommit()
        payloadFile(current).delete()
        current.history?.let { payloadFile(id, it.generation).delete() }
        Unit
    }

    /** Activate only the locally verified prior generation; never change the high-water mark. */
    internal fun restorePrevious(id: String, expectedRevision: String?, now: Long = System.currentTimeMillis() / 1000) = locked {
        val records = readIndex()
        val current = records.firstOrNull { it.set.id == id && it.set.revision == expectedRevision } ?: throw stale()
        val archived = current.history ?: throw stale()
        if (archived.expiry <= now) throw RuleSetException("规则集下载或签名校验失败，已保留旧版本")
        val prior = current.archive() ?: throw stale()
        val selected = Record(current.set.copy(
            sha256 = archived.digest, entryCount = archived.count, activeVerifiedVersion = archived.version,
            activeVerifiedExpiresAt = archived.expiry,
            previousVerifiedVersion = prior.version, autoRefresh = false, revision = generation(),
            updatedAtMillis = System.currentTimeMillis(),
        ), archived.generation, prior, archived.expiry)
        // Read and authenticate the old payload before changing the single durable index pointer.
        readEntries(selected)
        val next = records.map { if (it === current) selected else it }
        validateLimits(next)
        saveIndex(next)
        finishCommit()
    }

    private fun commit(records: List<Record>, candidate: RemoteRuleSet, entries: List<String>): RemoteRuleSet {
        val previous = records.find { it.set.id == candidate.id }
        val history = if (candidate.signedTrust != null && previous?.set?.signedTrust?.publicKey == candidate.signedTrust.publicKey) previous.archive() else null
        val stored = candidate.copy(sha256 = RuleSetParser.sha256(entries), entryCount = entries.size,
            updatedAtMillis = System.currentTimeMillis(), revision = generation(),
            activeVerifiedVersion = candidate.signedTrust?.version, previousVerifiedVersion = history?.version,
            activeVerifiedExpiresAt = candidate.signedTrust?.expiresAt)
        val record = Record(stored, generation(), history)
        // Updating a set must not change first-match rule precedence.
        val next = if (previous == null) records + record else records.map { if (it === previous) record else it }
        validateLimits(next)
        val payload = payloadFile(record)
        writeAtomic(payload, secretBox.encrypt(entries.joinToString("\n").toByteArray(Charsets.UTF_8), payloadAad(stored.id)))
        try {
            // Persist the payload directory entry before publishing a pointer to it.
            syncDirectory()
            saveIndex(next)
        } catch (error: Exception) {
            payload.delete()
            throw error
        }
        // If durability cannot be confirmed after publication, retain both generations.
        finishCommit()
        previous?.let {
            if (history == null || it.generation != history.generation) payloadFile(it).delete()
            it.history?.let { old -> payloadFile(stored.id, old.generation).delete() }
        }
        return stored
    }

    private fun readIndex(): List<Record> {
        if (!index.exists()) {
            // A missing index beside encrypted payloads is recovery state, not a new empty store.
            check(requireNotNull(directory.listFiles()).none { it.extension == "enc" })
            return emptyList()
        }
        val array = JSONArray(secretBox.decrypt(index.readText(), INDEX_AAD).toString(Charsets.UTF_8))
        require(array.length() <= RuleSetParser.MAX_SETS)
        val records = (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            val legacy = !item.has("generation")
            val generation = if (legacy) null else item.getString("generation").also { require(GENERATION.matches(it)) }
            val revision = if (item.has("revision")) item.getString("revision").also { require(GENERATION.matches(it)) }
                else "legacy:" + RuleSetParser.sha256(listOf(item.toString()))
            val set = RemoteRuleSet(
                id = item.getString("id"), name = item.getString("name"), url = item.getString("url"),
                behavior = RuleSetBehavior.valueOf(item.getString("behavior")),
                action = LocalRuleAction.valueOf(item.getString("action")),
                enabled = if (item.has("enabled")) item.get("enabled").let { require(it is Boolean); it } else true,
                sha256 = item.getString("sha256").also { require(HASH.matches(it)) },
                entryCount = item.getInt("entries").also { require(it in 1..RuleSetParser.MAX_ENTRIES_PER_SET) },
                updatedAtMillis = item.getLong("updated").takeIf { it > 0 }, revision = revision,
                autoRefresh = if (item.has("autoRefresh")) item.get("autoRefresh").let { require(it is Boolean); it } else false,
                signedTrust = if (!item.has("signer")) {
                    require(!item.has("signedVersion") && !item.has("signedExpiry"))
                    null
                } else SignedRuleTrust(
                    item.getString("signer"),
                    item.getLong("signedVersion").also { require(it > 0) },
                    item.getLong("signedExpiry").also { require(it in 1..253402300799) },
                ),
            )
            require(!set.autoRefresh || set.supportsScheduledVerification)
            normalize(set)
            val watermark = set.signedTrust
            val activeVersion = if (item.has("activeVersion")) item.getLong("activeVersion") else watermark?.version
            val activeExpiry = if (item.has("activeExpiry")) item.getLong("activeExpiry") else watermark?.expiresAt
            require((activeVersion == null) == (watermark == null) && (activeExpiry == null) == (watermark == null))
            if (watermark != null) {
                require(generation != null && activeVersion != null && activeVersion in 1..watermark.version &&
                    activeExpiry != null && activeExpiry in 1..253402300799)
            }
            val history = item.optJSONObject("history")?.let { archived ->
                require(watermark != null)
                History(
                    generation = archived.getString("generation").also { require(GENERATION.matches(it) && it != generation) },
                    version = archived.getLong("version").also { require(it in 1..watermark.version && it != activeVersion) },
                    expiry = archived.getLong("expiry").also { require(it in 1..253402300799) },
                    digest = archived.getString("digest").also { require(HASH.matches(it)) },
                    count = archived.getInt("count").also { require(it in 1..RuleSetParser.MAX_ENTRIES_PER_SET) },
                )
            }
            require(!item.has("history") || history != null)
            Record(set.copy(activeVerifiedVersion = activeVersion, previousVerifiedVersion = history?.version,
                activeVerifiedExpiresAt = activeExpiry), generation, history, activeExpiry)
        }
        validateLimits(records)
        return records
    }

    private fun readEntries(record: Record): List<String> {
        val set = record.set
        val rawBytes = secretBox.decrypt(payloadFile(record).readText(), payloadAad(set.id))
        val body = rawBytes.toString(Charsets.UTF_8)
        // Stored payloads are written in canonical newline-joined form whose exact UTF-8 SHA-256
        // is authenticated in index.enc. When the hash matches, avoid re-running up to 200k
        // per-line validators on every VPN start while keeping identical integrity checks.
        if (set.sha256 != null && set.entryCount > 0 && RuleSetParser.sha256Bytes(rawBytes) == set.sha256) {
            val fast = ArrayList<String>(set.entryCount)
            var start = 0
            val len = body.length
            var validCanonical = len > 0
            while (validCanonical && start <= len) {
                val end = body.indexOf('\n', start).let { if (it < 0) len else it }
                if (end == start) {
                    validCanonical = false
                    break
                }
                fast.add(body.substring(start, end))
                if (end == len) break
                start = end + 1
            }
            if (validCanonical && fast.size == set.entryCount) return fast
        }
        val entries = RuleSetParser.parse(body, set.behavior)
        require(entries.size == set.entryCount && RuleSetParser.sha256(entries) == set.sha256)
        return entries
    }

    private fun normalize(candidate: RemoteRuleSet): RemoteRuleSet {
        if (!ID.matches(candidate.id)) throw RuleSetException("规则集标识无效")
        val name = clipRuleSetName(candidate.name.trim()).ifEmpty { throw RuleSetException("请填写规则集名称") }
        val url = candidate.url.trim()
        if (!url.startsWith("https://", ignoreCase = true)) throw RuleSetException("规则集地址必须使用 HTTPS")
        val trust = candidate.signedTrust?.let {
            val pin = it.publicKey.trim()
            if (SignedRuleFeed.fingerprint(pin) == null || url.any { c -> c.code !in 0x21..0x7e }) {
                throw RuleSetException("规则集发布者公钥无效")
            }
            it.copy(publicKey = pin)
        }
        return candidate.copy(name = name, url = url, signedTrust = trust)
    }

    private fun validateLimits(records: List<Record>) {
        require(records.map { it.set.id.lowercase() }.toSet().size == records.size)
        if (records.size > RuleSetParser.MAX_SETS) throw tooMany()
        if (records.filter { it.set.enabled }.sumOf { it.set.entryCount } > RuleSetParser.MAX_TOTAL_ENTRIES) {
            throw RuleSetException("已启用规则集合计超过 ${RuleSetParser.MAX_TOTAL_ENTRIES} 条上限")
        }
    }

    private fun saveIndex(records: List<Record>) {
        val array = JSONArray()
        records.forEach { record ->
            val set = record.set
            val item = JSONObject().put("id", set.id).put("name", set.name).put("url", set.url)
                .put("behavior", set.behavior.name).put("action", set.action.name).put("enabled", set.enabled)
                .put("sha256", set.sha256).put("entries", set.entryCount).put("updated", set.updatedAtMillis ?: 0L)
            if (set.autoRefresh) item.put("autoRefresh", true)
            set.signedTrust?.let { trust ->
                item.put("signer", trust.publicKey).put("signedVersion", trust.version).put("signedExpiry", trust.expiresAt)
                    .put("activeVersion", set.activeVerifiedVersion).put("activeExpiry", record.activeExpiry)
                record.history?.let { archived ->
                    item.put("history", JSONObject().put("generation", archived.generation).put("version", archived.version)
                        .put("expiry", archived.expiry).put("digest", archived.digest).put("count", archived.count))
                }
            }
            // Legacy entries retain their old pointer until their own successful update.
            if (record.generation != null) item.put("generation", record.generation)
            if (set.revision?.startsWith("legacy:") != true) item.put("revision", set.revision)
            array.put(item)
        }
        writeAtomic(index, secretBox.encrypt(array.toString().toByteArray(Charsets.UTF_8), INDEX_AAD))
    }

    private fun payloadFile(record: Record): File = payloadFile(record.set.id, record.generation)

    private fun payloadFile(id: String, generation: String?): File =
        File(directory, generation?.let { "$id.$it.enc" } ?: "$id.enc")

    private fun payloadAad(id: String) = "weave.rule-set.$id.v1".toByteArray(Charsets.UTF_8)

    private fun writeAtomic(target: File, content: String) {
        val pending = File.createTempFile(target.name, ".pending", directory)
        try {
            FileOutputStream(pending).use { output ->
                output.write(content.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun syncDirectory() {
        val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
    }

    private fun finishCommit() {
        try { syncDirectory() } catch (_: Exception) {
            throw RuleSetException("规则集写入结果尚未确认，旧数据已保留；请重新加载核验")
        }
    }

    private fun stale() = RuleSetException("规则集已被修改或删除，请重新加载后再试")
    private fun tooMany() = RuleSetException("最多添加 ${RuleSetParser.MAX_SETS} 个规则集")
    private fun generation() = UUID.randomUUID().toString().replace("-", "")

    private companion object {
        val STORE_LOCK = Any()
        const val DIRECTORY = "rule-sets"
        const val INDEX_FILE = "index.enc"
        val INDEX_AAD = "weave.rule-sets.index.v1".toByteArray(Charsets.UTF_8)
        val ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        val GENERATION = Regex("[0-9a-f]{32}")
        val HASH = Regex("[0-9a-f]{64}")
    }
}
