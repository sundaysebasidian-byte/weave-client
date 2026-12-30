package io.weave.client.subscription

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import io.weave.client.WeaveProcess
import io.weave.client.data.crossProcessPreferences
import io.weave.client.data.ProfileStorage
import io.weave.client.security.AndroidKeystoreSecretBox
import io.weave.client.security.SecretBox
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import io.weave.client.transfer.SubscriptionShareSelection
import io.weave.client.transfer.TransferSubscription
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

data class StoredSubscription(
    val id: String,
    val name: String,
    val nodeCount: Int,
    val format: SubscriptionFormat,
    val nodes: List<StoredNode>,
    val hasPayload: Boolean,
    val usage: SubscriptionUsage? = null,
    val updatedAtMillis: Long? = null,
    val updateIntervalHours: Int? = null,
    internal val localCadenceName: String? = null,
    internal val manualNode: Boolean = false,
    internal val options: SubscriptionOptions = SubscriptionOptions.DEFAULT,
    internal val optionsRevision: String? = null,
    internal val position: Int? = null,
    internal val optionsUnreadable: Boolean = false,
)

internal fun StoredSubscription.dueForScheduledRefresh(now: Long, globalHours: Int) =
    SourceCadence.stored(localCadenceName).due(now, updatedAtMillis, globalHours, updateIntervalHours)

data class StoredNode(
    val id: String,
    val name: String,
    val protocol: String,
)

internal data class NewSubscriptionBatchEntry(val name: String, val source: String, val payload: String,
    val parsed: ParsedSubscription, val counts: SubscriptionImportCounts)

// Not a data class: the decrypted source must not appear in generated diagnostics.
internal class StoredSubscriptionSnapshot(val record: StoredSubscription, val source: String, val revision: String)

// Opaque snapshots avoid generated diagnostics containing decrypted subscription sources.
internal class SubscriptionTransferSnapshot(
    val index: Map<String, *>,
    val ids: List<String>,
    val previous: List<StoredSubscriptionSnapshot?>,
)

// Constructor maintenance and the first catalog projection run synchronously on the
// same IO thread. Reuse only a successfully authenticated, still-current index; never
// retain decoded metadata on a store or across startup, suspend, or subsequent reads.
private class StartupIndexRead {
    private class Decoded(val envelope: String, val nodes: List<StoredNode>)
    private val rows = mutableMapOf<SubscriptionSecretStore, MutableMap<String, Decoded>>()

    fun remember(store: SubscriptionSecretStore, id: String, envelope: String, nodes: List<StoredNode>) {
        rows.getOrPut(store, ::mutableMapOf)[id] = Decoded(envelope, nodes)
    }

    fun take(store: SubscriptionSecretStore, id: String, envelope: String): List<StoredNode>? =
        rows[store]?.remove(id)?.takeIf { it.envelope == envelope }?.nodes
}

private val startupIndexes = ThreadLocal<StartupIndexRead>()

internal fun <T> withValidatedStartupSubscriptionIndexes(read: () -> T): T {
    if (startupIndexes.get() != null) return read()
    startupIndexes.set(StartupIndexRead())
    return try { read() } finally { startupIndexes.remove() }
}

class SubscriptionSecretStore(
    context: Context,
    private val secretBox: SecretBox = AndroidKeystoreSecretBox(),
) {
    private val appContext = context.applicationContext
    private val preferences get() = appContext.crossProcessPreferences(PREFERENCES_NAME)
    private val payloadDirectory = File(appContext.noBackupFilesDir, PAYLOAD_DIRECTORY)
    private val lockFile = File(appContext.noBackupFilesDir, LOCK_FILE)

    init {
        locked {
            payloadDirectory.mkdirs()
            // The VPN process only reads subscriptions. Cleanup, migration and index repair are
            // owned by the UI process so a runtime start can never race an import.
            if (!WeaveProcess.isVpnProcess) {
                var snapshot = preferences
                cleanPayloadDirectory(payloadDirectory, snapshot)
                if (migrateLegacyNodeMetadata(snapshot)) {
                    snapshot = preferences
                }
                repairNodeIndexes(snapshot)
            }
        }
    }

    /**
     * Serializes store access across threads (monitor) and across the UI and `:vpn` processes
     * (file lock). JVM file locks are not reentrant, so nested calls reuse the outer lock.
     */
    private inline fun <T> locked(block: () -> T): T = ProfileStorage.access(appContext) { synchronized(STORE_LOCK) {
        if (lockDepth > 0) {
            lockDepth++
            try {
                return block()
            } finally {
                lockDepth--
            }
        }
        RandomAccessFile(lockFile, "rw").use { file ->
            file.channel.lock().use {
                val index = File(appContext.applicationInfo.dataDir, "shared_prefs/$PREFERENCES_NAME.xml")
                if (!index.exists() && !File(index.path + ".bak").exists() && payloadDirectory.isDirectory) {
                    check(requireNotNull(payloadDirectory.listFiles()).none { it.extension in setOf(ENCRYPTED_PAYLOAD_EXTENSION, DELETED_PAYLOAD_EXTENSION) }) {
                        "订阅索引缺失，已保留加密正文；请检查备份"
                    }
                }
                lockDepth = 1
                try {
                    return block()
                } finally {
                    lockDepth = 0
                }
            }
        }
    } }

    private class SaveEntry(val id: String, val name: String, val source: String, val payload: String,
        val parsed: ParsedSubscription, val counts: SubscriptionImportCounts?, val metadata: SubscriptionRemoteMetadata?,
        val historicalIds: List<StoredNode>? = null, val reviewed: Boolean = false,
        val rememberPrevious: Boolean = false, val restoreTags: Map<String, String> = emptyMap(),
        val backup: SubscriptionBackupSettings? = null)
    private class StagedSave(val record: StoredSubscription, val payload: File, val obsoleteFiles: List<File>)

    internal fun saveNewRemote(
        epoch: String, name: String, url: String, payload: String, parsed: ParsedSubscription,
        counts: SubscriptionImportCounts?, metadata: SubscriptionRemoteMetadata?, coroutine: CoroutineContext,
    ): StoredSubscription = locked {
        check(ProfileStorage.restoreEpoch(appContext) == epoch)
        val snapshot = preferences
        check(snapshot.getStringSet(KEY_IDS, null).orEmpty().none { readUrl(it, snapshot) == url })
        save(name, url, payload, parsed, counts = counts, remoteMetadata = metadata, coroutine = coroutine)
    }

    fun save(
        name: String,
        url: String,
        payload: String,
        parsed: ParsedSubscription,
        id: String = UUID.randomUUID().toString(),
        counts: SubscriptionImportCounts? = null,
        remoteMetadata: SubscriptionRemoteMetadata? = null,
        coroutine: CoroutineContext = EmptyCoroutineContext,
    ): StoredSubscription = locked {
        commitBatch(listOf(SaveEntry(id, name, url, payload, parsed, counts, remoteMetadata)), coroutine).single()
    }

    internal fun saveNewBatch(entries: List<NewSubscriptionBatchEntry>,
        coroutine: CoroutineContext = EmptyCoroutineContext): List<StoredSubscription> = locked {
        require(entries.isNotEmpty() && entries.size <= 20)
        require(entries.all { it.parsed.nodeCount > 0 })
        commitBatch(entries.map { SaveEntry(UUID.randomUUID().toString(), it.name, it.source, it.payload,
            it.parsed, it.counts, null) }, coroutine)
    }

    /** Resolve identities and capture revisions before provider downloads or parsing can suspend. */
    internal fun captureTransfer(
        items: List<TransferSubscription>,
        preserveIds: Boolean = false,
        selectedFile: Boolean = false,
    ): SubscriptionTransferSnapshot = locked {
        require(items.isNotEmpty()) { "传输中没有订阅" }
        val incomingIds = items.map { item ->
            item.id.trim().takeIf(String::isNotEmpty)?.let {
                require(TRANSFER_ID.matches(it)) { "传输中的订阅 ID 无效" }
                UUID.fromString(it).toString()
            }
        }
        if (preserveIds) require(incomingIds.all { it != null }) { "备份中的订阅缺少 ID" }
        check(incomingIds.filterNotNull().let { it.size == it.distinct().size }) { "传输中包含重复的订阅 ID，已停止同步" }
        val snapshot = preferences
        val records = readRecords(snapshot, includeNodes = false)
        val index = snapshot.all
        check(records.mapTo(hashSetOf()) { it.id } == snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty()) {
            "订阅索引无法完整读取，已停止同步"
        }
        val byId = records.asReversed().associateBy { it.id.lowercase() }
        val byName by lazy(LazyThreadSafetyMode.NONE) {
            TransferSourceLookup(records.groupBy { if (selectedFile) normalizeName(it.name) else it.name }) {
                readUrl(it.id, snapshot)
            }
        }
        val previous = items.mapIndexed { i, item ->
            val exact = incomingIds[i]?.let(byId::get)
            val matched = when {
                exact != null -> exact
                preserveIds || selectedFile && !item.source.startsWith("https://", ignoreCase = true) -> null
                else -> byName.match(normalizeName(item.name), item.source)
            }
            matched?.let { readForUpdate(it.id, snapshot) }
        }
        val ids = items.indices.map { i -> previous[i]?.record?.id ?: incomingIds[i] ?: UUID.randomUUID().toString() }
        check(ids.size == ids.distinct().size) { "传输中包含重复的同一订阅，已停止同步" }
        SubscriptionTransferSnapshot(index, ids, previous)
    }

    internal fun saveTransferredBatch(snapshot: SubscriptionTransferSnapshot, entries: List<NewSubscriptionBatchEntry>,
        coroutine: CoroutineContext, backup: List<SubscriptionBackupSettings>? = null): List<StoredSubscription> = locked {
        require(entries.isNotEmpty() && entries.size == snapshot.ids.size)
        require(backup == null || backup.size == entries.size)
        coroutine.ensureActive()
        check(preferences.all == snapshot.index) { "本地订阅已变化，请重新同步" }
        snapshot.previous.filterNotNull().forEach { requireRevision(it.record.id, it.revision) }
        commitBatch(entries.mapIndexed { i, entry ->
            val changedSource = snapshot.previous[i]?.source?.let { it != entry.source } == true
            SaveEntry(snapshot.ids[i], entry.name, entry.source, entry.payload, entry.parsed, entry.counts,
                if (changedSource) SubscriptionRemoteMetadata(null, null) else null, backup = backup?.get(i))
        }, coroutine)
    }

    private fun StoredSubscription.forTransfer(snapshot: SharedPreferences) =
        TransferSubscription(name.toTransferName(), readUrl(id, snapshot), readPayload(id, snapshot), id)

    internal fun exportForTransfer(selectedIds: Set<String>): List<TransferSubscription> = locked {
        val snapshot = preferences
        selectedTransferRecords(snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty(), selectedIds) {
            readRecord(it, snapshot, includeNodes = false)
        }.map { it.forTransfer(snapshot) }
    }

    internal class BackupRow(val item: TransferSubscription, val settings: SubscriptionBackupSettings, val ordered: Boolean)

    internal fun exportAllForBackup(): List<TransferSubscription> = backupRows().map { it.item }

    internal fun backupRows(): List<BackupRow> = locked {
        val snapshot = preferences
        // WebDAV compares serialized snapshots, including the order of subscriptions.
        val records = readRecords(snapshot) { it.name.toTransferName() }
        check(records.mapTo(linkedSetOf()) { it.id } == snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty() &&
            records.all { it.nodes.size == it.nodeCount }) { "订阅索引无法完整读取，已停止备份" }
        // Never upload a degraded snapshot over a known-good backup.
        check(records.none { it.optionsUnreadable }) { "无法读取此订阅设置" }
        records.sortedBy { it.position ?: Int.MAX_VALUE }.map { record ->
            val settings = SubscriptionBackupSettings(
                record.options.userAgent.takeIf { it.isNotEmpty() },
                record.options.hiddenWords.takeIf { it.isNotEmpty() },
                SourceCadence.stored(record.localCadenceName).takeUnless { it == SourceCadence.INHERIT },
            )
            BackupRow(record.forTransfer(snapshot), settings, record.position != null)
        }
    }

    /** Staged generations remain unreachable until a single complete index commit succeeds. */
    private fun commitBatch(entries: List<SaveEntry>, coroutine: CoroutineContext,
        editMetadata: (SharedPreferences.Editor) -> Unit = {}): List<StoredSubscription> {
        coroutine.ensureActive()
        val snapshot = preferences
        val ids = snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty().toMutableSet()
        // Transaction validation is keyed by ID; display-name sorting and case folding do no work here.
        val existingMeta = ids.associateWith { id ->
            checkNotNull(readRecord(id, snapshot, includeNodes = false)) { "订阅索引无法完整读取，已停止同步" }
        }
        // Persist an empty index before staging the very first payload file so a crash or Error
        // before commit does not trip the missing-index guard on the next launch.
        val index = File(appContext.applicationInfo.dataDir, "shared_prefs/$PREFERENCES_NAME.xml")
        if (ids.isEmpty() && !index.exists() && !File(index.path + ".bak").exists()) {
            check(snapshot.edit().putStringSet(KEY_IDS, emptySet()).commit()) {
                "Unable to initialize encrypted subscription index"
            }
        }
        val editor = snapshot.edit()
        val staged = mutableListOf<StagedSave>()
        try {
            entries.forEach { entry ->
                coroutine.ensureActive()
                val old = existingMeta[entry.id]?.let { meta ->
                    meta.copy(nodes = readNodeMetadata(entry.id, snapshot))
                }
                staged += stageSave(editor, snapshot, entry, old)
                ids += entry.id
            }
            coroutine.ensureActive()
            editMetadata(editor)
            check(editor.putStringSet(KEY_IDS, ids).commit()) { "Unable to persist encrypted subscription batch" }
        } catch (error: Throwable) {
            // A failed platform commit may have an uncertain outcome. Only remove candidates
            // proven unreachable by a fresh index; retain everything if that read also fails.
            val referenced = try { referencedPayloadNames() } catch (_: Exception) { null }
            if (referenced != null) staged.filterNot { it.payload.name in referenced }.forEach { it.payload.delete() }
            throw error
        }
        staged.forEach { it.obsoleteFiles.forEach(File::delete) }
        return staged.map { it.record }
    }

    private fun stageSave(
        editor: SharedPreferences.Editor,
        snapshot: SharedPreferences,
        entry: SaveEntry,
        old: StoredSubscription?,
    ): StagedSave {
        val name = normalizeName(entry.name)
        val encryptedSource = secretBox.encrypt(entry.source.toByteArray(Charsets.UTF_8), entry.id.toByteArray(Charsets.UTF_8))
        val encryptedPayload = secretBox.encrypt(entry.payload.toByteArray(Charsets.UTF_8), "${entry.id}:payload".toByteArray(Charsets.UTF_8))
        val nodes = entry.historicalIds ?: run {
            val reusable = HashMap<String, ArrayDeque<StoredNode>>()
            for (node in old?.nodes.orEmpty().numberedAs(entry.parsed.nodes)) {
                reusable.getOrPut(nodeKey(node.name, node.protocol)) { ArrayDeque() }.addLast(node)
            }
            val occurrences = mutableMapOf<String, Int>()
            val ids by lazy(LazyThreadSafetyMode.NONE) { MessageDigest.getInstance("SHA-256") }
            entry.parsed.nodes.map { node ->
                val fingerprint = nodeKey(node.name, node.protocol)
                val occurrence = occurrences.getOrDefault(fingerprint, 0)
                occurrences[fingerprint] = occurrence + 1
                val manualId = if (old?.manualNode == true && entry.source.isManualSource() && entry.parsed.nodes.size == 1) old.nodes.single().id else null
                StoredNode(manualId ?: reusable[fingerprint]?.removeFirstOrNull()?.id ?: subscriptionNodeId(ids, fingerprint, occurrence),
                    node.name, node.protocol)
            }
        }
        val encryptedNodes = encryptNodeMetadata(entry.id, nodes)
        val generation = UUID.randomUUID().toString().replace("-", "")
        val previousPayload = payloadFile(entry.id, snapshot).takeIf(File::isFile)
        val savedFiles = checkpointFiles(entry.id, snapshot)
        // Manual pins are source-specific. The one automatic rollback slot is separate.
        val previous = previousSlot(entry.id, snapshot)
        val previousFile = previous?.let { checkpointFile(entry.id, it.second) }
        // One locked generation backs checkpoints, alert receipts and tags; decrypt its URL at most once.
        val oldSource by lazy(LazyThreadSafetyMode.NONE) { readUrl(entry.id, snapshot) }
        val sameSource by lazy(LazyThreadSafetyMode.NONE) { old != null && entry.source == oldSource }
        if (snapshot.contains(key(entry.id, "cycle_day")) && !sameSource) editor.remove(key(entry.id, "cycle_day"))
        val keepSaved = savedFiles.isNotEmpty() && sameSource
        val rollback = when {
            entry.rememberPrevious && old != null && previousPayload != null -> {
                val version = snapshot.getString(key(old.id, "payload_generation"), null) ?: "legacy"
                check(old.nodes.isNotEmpty() && old.nodes.size == old.nodeCount) { "节点索引无法完整读取" }
                val index = old.nodes.joinToString("\n", transform = ::encodeStoredSubscriptionNode)
                val bound = bindCheckpointIndex(old.id, version, previousPayload.readBytes(), index)
                writeCheckpoint(editor, old.id, PREVIOUS, SavedCheckpoint(version, bound, null))
                editor.putString(key(old.id, "previous_tags"), snapshot.getString(key(old.id, "local_node_tags"), null))
                previousPayload
            }
            previous != null && sameSource && entry.reviewed -> previousFile
            else -> {
                writeCheckpoint(editor, entry.id, PREVIOUS, null)
                editor.remove(key(entry.id, "previous_tags"))
                null
            }
        }
        // Do not carry a private header or consent to a different authority.
        val current = old?.options ?: SubscriptionOptions.DEFAULT
        val changedAuthority = old != null && (current.userAgent.isNotEmpty() || current.retryViaProxy || old.optionsUnreadable) &&
            !sameSource && !sameSubscriptionAuthority(oldSource, entry.source)
        val local = if (changedAuthority) current.copy(userAgent = "", retryViaProxy = false) else current
        val options = entry.backup?.merge(local) ?: local
        val replaceUnreadable = old?.optionsUnreadable == true && (changedAuthority || entry.backup != null)
        val optionsRevision = if (options != current || replaceUnreadable) writeOptions(editor, entry.id, options)
            else old?.optionsRevision
        entry.backup?.cadence?.let { editor.putString(key(entry.id, "local_cadence"), it.name) }
        if (!keepSaved) CHECKPOINT_SLOTS.forEach { writeCheckpoint(editor, entry.id, it, null) }
        if (old != null && snapshot.contains(key(entry.id, "last_alert")) && !sameSource) {
            editor.remove(key(entry.id, "last_alert"))
        }
        val obsolete = (listOfNotNull(previousPayload, previousFile) + savedFiles).distinct()
            .filterNot { it == rollback || keepSaved && it in savedFiles }
        val tagsField = key(entry.id, "local_node_tags")
        if (old != null && (snapshot.contains(tagsField) || entry.restoreTags.isNotEmpty())) {
            if (!sameSource && !entry.reviewed) editor.remove(tagsField)
            else {
                val tags = readNodeTags(entry.id, snapshot)
                val live = nodes.mapTo(mutableSetOf()) { it.id }
                // Only resurrect tags of nodes that left the catalog. Respect intervening removals.
                val restored = if (entry.restoreTags.isEmpty()) emptyMap() else
                    entry.restoreTags - old.nodes.map(StoredNode::id).toSet()
                val retained = (restored + tags).filterKeys(live::contains)
                if (retained != tags) writeNodeTags(editor, entry.id, retained)
            }
        }
        val payload = writePayloadCandidate(entry.id, generation, encryptedPayload)
        val updated = System.currentTimeMillis()
        editor.putString(key(entry.id, "name"), name)
            .putBoolean(key(entry.id, "manual_node"), entry.source.isManualSource())
            .putString(key(entry.id, "url"), encryptedSource)
            .putInt(key(entry.id, "nodes"), entry.parsed.nodeCount)
            .putString(key(entry.id, "import_counts"), entry.counts?.encode())
            .putString(key(entry.id, "format"), entry.parsed.format.name)
            .putString(key(entry.id, "node_metadata_encrypted"), encryptedNodes)
            .putInt(key(entry.id, "node_index_version"), NODE_INDEX_VERSION)
            .remove(key(entry.id, "node_metadata"))
            .putString(key(entry.id, "payload_generation"), generation)
            .putLong(key(entry.id, "updated_at"), updated)
        entry.metadata?.let { writeRemoteMetadata(editor, entry.id, it) }
        val record = StoredSubscription(entry.id, name, entry.parsed.nodeCount, entry.parsed.format,
            nodes, true,
            if (entry.metadata != null) entry.metadata.usage else old?.usage, updated,
            if (entry.metadata != null) entry.metadata.updateIntervalHours else old?.updateIntervalHours,
            localCadenceName = entry.backup?.cadence?.name ?: old?.localCadenceName, manualNode = entry.source.isManualSource(),
            options = options, optionsRevision = optionsRevision, position = old?.position,
            optionsUnreadable = old?.optionsUnreadable == true && !replaceUnreadable)
        return StagedSave(record, payload, obsolete)
    }

    fun saveReviewed(id: String, expectedRevision: String, name: String, source: String,
        payload: String, parsed: ParsedSubscription, counts: SubscriptionImportCounts,
        remoteMetadata: SubscriptionRemoteMetadata? = null,
        coroutine: CoroutineContext = EmptyCoroutineContext): StoredSubscription = locked {
        val remember = withUpdatePayload(id, preferences) { body, current ->
            check(current.revision == expectedRevision) { "订阅已变化，请重新预览" }
            !current.record.manualNode && body != payload
        }
        commitBatch(listOf(SaveEntry(id, name, source, payload, parsed, counts, remoteMetadata,
            reviewed = true, rememberPrevious = remember)), coroutine).single()
    }

    /** An unchanged provider response advances the schedule, not the live tunnel or its rollback history. */
    internal fun saveAutomaticRefresh(previous: StoredSubscriptionSnapshot, payload: String, parsed: ParsedSubscription,
        counts: SubscriptionImportCounts, metadata: SubscriptionRemoteMetadata, coroutine: CoroutineContext): Boolean = locked {
        val p = preferences
        val id = previous.record.id
        val record = requireNotNull(readIndexedRecord(id, p)) { "订阅不存在" }
        val source = readUrl(id, p)
        val currentBody = readPayload(id, p)
        check(updateRevision(record, currentBody, source) == previous.revision) { "订阅已变化，请重新预览" }
        coroutine.ensureActive()
        if (currentBody != payload) {
            commitBatch(listOf(SaveEntry(id, record.name, source, payload, parsed, counts, metadata,
                reviewed = true, rememberPrevious = true)), coroutine)
            return@locked true
        }
        val edit = p.edit().putLong(key(id, "updated_at"), System.currentTimeMillis())
            .putString(key(id, "import_counts"), counts.encode())
        writeRemoteMetadata(edit, id, metadata)
        check(edit.commit()) { "Unable to persist subscription metadata" }
        false
    }

    internal fun applyCheckpoint(id: String, expectedRevision: String, expectedCheckpoint: String,
        name: String, source: String, prepared: PreparedSubscription, coroutine: CoroutineContext): StoredSubscription = locked {
        val snapshot = preferences
        requireRevision(id, expectedRevision)
        val slot = resolveCheckpoint(id, snapshot, expectedCheckpoint)
        val encrypted = checkpointFile(id, slot.second).readBytes()
        val historical = restoreCheckpointNodeIds(checkpointNodes(id, snapshot, slot, encrypted), prepared.second.nodes)
        commitBatch(listOf(SaveEntry(id, name, source, prepared.first, prepared.second, prepared.counts, null,
            historicalIds = historical, reviewed = true, rememberPrevious = slot.first == PREVIOUS,
            restoreTags = if (slot.first == PREVIOUS) readNodeTags(id, snapshot, "previous_tags") else emptyMap())),
            coroutine).single()
    }

    internal fun manualBatchRows(): List<ManualBatchRow> = locked {
        val p = preferences
        val epoch = ProfileStorage.restoreEpoch(appContext)
        readRecords(p, includeNodes = false).filter { it.manualNode }.map { record ->
            val node = readNodeMetadata(record.id, p).single()
            ManualBatchRow(record.id, node.id, node.name, readNodeTags(record.id, p)[node.id],
                checkNotNull(p.getString(key(record.id, "payload_generation"), null)), epoch,
                p.getLong(key(record.id, "local_tag_revision"), 0L))
        }.sortedWith(compareBy({ it.name }, { it.sourceId }))
    }

    internal fun editManualBatch(rows: List<ManualBatchRow>, prefix: String?, setTag: Boolean, tag: String?,
        coroutine: CoroutineContext) = locked {
        require(prefix != null || setTag)
        require(tag == null || setTag && ReviewNodeTags.normalize(tag) == tag)
        val names = ManualNodeBatch.names(rows, prefix)
        val p = preferences
        val epoch = ProfileStorage.restoreEpoch(appContext)
        val ids = p.getStringSet(KEY_IDS, emptySet()).orEmpty()
        val writes = mutableListOf<SaveEntry>()
        val labels = mutableMapOf<String, Pair<Map<String, String>, Long>>()
        val parser = SubscriptionPayloadParser()
        for (row in rows) {
            coroutine.ensureActive()
            val id = row.sourceId
            check(id in ids && row.epoch == epoch && p.getBoolean(key(id, "manual_node"), false) &&
                p.getString(key(id, "payload_generation"), null) == row.generation &&
                p.getLong(key(id, "local_tag_revision"), 0L) == row.labelRevision &&
                readUrl(id, p).isManualSource())
            val node = readNodeMetadata(id, p).single()
            check(node.id == row.nodeId && node.name == row.name)
            val oldTags = readNodeTags(id, p)
            check(oldTags[node.id] == row.label)
            if (setTag && tag != row.label) {
                check(row.labelRevision in 0 until Long.MAX_VALUE)
                labels[id] = oldTags.toMutableMap().apply {
                    if (tag == null) remove(node.id) else put(node.id, tag)
                } to (row.labelRevision + 1)
            }
            val name = names.getValue(id)
            if (row.name != name) {
                val root = ClashYamlCodec.read(readPayload(id, p))
                val raw = ManualSocksNode.singleEntry(root)
                check(raw["name"] == row.name && ManualNodeDraft.read(raw) != null)
                // The complete mapping survives; change only its name. Never round-trip credentials through UI.
                val payload = ClashYamlCodec.write(mapOf("proxies" to listOf(raw + ("name" to name))))
                val parsed = parser.parse(payload)
                check(parsed.nodeCount == 1 && parsed.nodes.single().name == name)
                val title = checkNotNull(p.getString(key(id, "name"), null))
                writes += SaveEntry(id, if (title == row.name) name else title, readUrl(id, p),
                    payload, parsed, importCounts(id, p), null)
            }
        }
        val update: (SharedPreferences.Editor) -> Unit = { edit ->
            for ((id, change) in labels) {
                writeNodeTags(edit, id, change.first)
                edit.putLong(key(id, "local_tag_revision"), change.second)
            }
        }
        coroutine.ensureActive()
        if (writes.isNotEmpty()) commitBatch(writes, coroutine, update)
        else if (labels.isNotEmpty()) check(p.edit().also(update).commit())
        Unit
    }

    internal fun nodeFields(node: io.weave.client.domain.ProxyNode, expected: OptionsEditor): Map<String, Any?> {
        val payload = locked {
            val p = preferences
            val id = node.subscriptionId
            check(ProfileStorage.restoreEpoch(appContext) == expected.epoch &&
                p.getString(key(id, "payload_generation"), null) == expected.generation)
            check(readNodeMetadata(id, p).single { it.id == node.id }.name == node.name)
            readPayload(id, p)
        }
        return SubscriptionPayloadParser().runtimeNodes(payload).single { it["name"] == node.name }
    }

    internal fun copyNode(id: String, nodeId: String): Pair<ManualNodeDraft, String> = locked {
        withUpdatePayload(id, preferences) { body, current ->
            val name = current.record.nodes.single { it.id == nodeId }.name
            val raw = SubscriptionPayloadParser().runtimeNodes(body).single { it["name"] == name }
            val draft = checkNotNull(ManualNodeDraft.read(raw))
            check(raw.keys.none { it == "ip-version" || it == "interface-name" })
            draft.materialize()
            draft to current.revision
        }
    }

    internal fun manualNodeSnapshot(id: String): Pair<String, StoredSubscriptionSnapshot> = locked {
        val snapshot = preferences
        withUpdatePayload(id, snapshot) { body, current ->
            require(current.record.manualNode && current.source.isManualSource())
            body to current
        }
    }

    internal fun readForUpdate(id: String): StoredSubscriptionSnapshot = locked {
        readForUpdate(id, preferences)
    }

    private fun readForUpdate(id: String, snapshot: SharedPreferences): StoredSubscriptionSnapshot =
        withUpdatePayload(id, snapshot) { _, current -> current }

    private inline fun <T> withUpdatePayload(id: String, snapshot: SharedPreferences,
        consume: (String, StoredSubscriptionSnapshot) -> T): T {
        val current = requireNotNull(readIndexedRecord(id, snapshot)) { "订阅不存在" }
        val source = readUrl(id, snapshot)
        val body = readPayload(id, snapshot)
        return consume(body, StoredSubscriptionSnapshot(current, source, updateRevision(current, body, source)))
    }

    // A restore can preserve every subscription byte, including its ID. Bind in-memory
    // receipts to the owning profile while holding the same lock as the read or write.
    private fun updateRevision(record: StoredSubscription, body: String, source: String): String {
        val epoch = ProfileStorage.restoreEpoch(appContext)
        val revision = subscriptionRevision(record, body, source)
        return if (epoch.isEmpty()) revision else "$epoch:$revision"
    }

    private fun requireRevision(id: String, expected: String) {
        check(readForUpdate(id).revision == expected) {
            "订阅已变化，请重新预览"
        }
    }

    fun importCounts(id: String): SubscriptionImportCounts? = locked { importCounts(id, preferences) }

    private fun importCounts(id: String, snapshot: SharedPreferences): SubscriptionImportCounts? =
        snapshot.getString(key(id, "import_counts"), null)?.let(SubscriptionImportCounts::decode)

    internal fun readEditor(id: String): Triple<StoredSubscription, String, SubscriptionImportCounts?>? = locked {
        val snapshot = preferences
        val record = readIndexedRecord(id, snapshot, includeNodes = false) ?: return@locked null
        Triple(record, readUrl(id, snapshot), importCounts(id, snapshot))
    }

    internal class ReviewBody(val text: String, val bytes: Long, val nodes: List<StoredNode>,
        val epoch: String, val generation: String, val labels: Map<String, String>, val tagRevision: Long)

    internal fun reviewBody(id: String, remainingBytes: Long): ReviewBody? = locked {
        val snapshot = preferences
        if (id !in snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty()) return@locked null
        val size = payloadFile(id, snapshot).length()
        if (size !in 1..minOf(remainingBytes, 4L * 1024 * 1024)) return@locked null
        val epoch = ProfileStorage.restoreEpoch(appContext)
        val generation = snapshot.getString(key(id, "payload_generation"), null).orEmpty()
        ReviewBody(readPayload(id, snapshot), size, readNodeMetadata(id, snapshot), epoch, generation,
            readNodeTags(id, snapshot), snapshot.getLong(key(id, "local_tag_revision"), 0L))
    }

    private fun readNodeTags(id: String, snapshot: SharedPreferences, field: String = "local_node_tags"): Map<String, String> =
        snapshot.getString(key(id, field), null)?.let {
            ReviewNodeTags.decode(secretBox.decrypt(it, "$id:local-node-tags:v1".toByteArray(Charsets.UTF_8))
                .toString(Charsets.UTF_8))
        }.orEmpty()

    private fun writeNodeTags(edit: SharedPreferences.Editor, id: String, tags: Map<String, String>) {
        val field = key(id, "local_node_tags")
        if (tags.isEmpty()) edit.remove(field)
        else edit.putString(field, secretBox.encrypt(ReviewNodeTags.encode(tags).toByteArray(Charsets.UTF_8),
            "$id:local-node-tags:v1".toByteArray(Charsets.UTF_8)))
    }

    internal fun changeReviewTags(origins: List<ExactNodeReview.Origin>, label: String?, undo: Boolean = false) = locked {
        require(origins.size in 2..ExactNodeReview.MAX_NODES && (label == null || ReviewNodeTags.normalize(label) == label))
        val snapshot = preferences
        val sources = origins.groupBy { it.sourceId }
        require(sources.size in 2..24)
        val epoch = ProfileStorage.restoreEpoch(appContext)
        val knownSources = snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty()
        val edit = snapshot.edit()
        for ((sourceId, entries) in sources) {
            check(sourceId in knownSources)
            val generation = snapshot.getString(key(sourceId, "payload_generation"), null).orEmpty()
            // A label can be edited away and back without changing its payload generation.
            // Bind edits to the displayed revision and undo to the very next revision.
            val revisionKey = key(sourceId, "local_tag_revision")
            val revision = snapshot.getLong(revisionKey, 0L)
            check(revision >= 0 && revision < Long.MAX_VALUE && (!undo || revision > 0))
            val expectedRevision = if (undo) revision - 1 else revision
            val tags = readNodeTags(sourceId, snapshot).toMutableMap()
            val ids = readNodeMetadata(sourceId, snapshot).mapTo(mutableSetOf()) { it.id }
            val changed = mutableSetOf<String>()
            for (origin in entries) {
                val identity = checkNotNull(origin.identity)
                check(identity.epoch == epoch && identity.sourceGeneration == generation && identity.nodeId in ids &&
                    identity.tagRevision == expectedRevision && changed.add(identity.nodeId))
                val expected = if (undo) label else identity.label
                val next = if (undo) identity.label else label
                check(tags[identity.nodeId] == expected)
                if (next == null) tags.remove(identity.nodeId) else tags[identity.nodeId] = next
            }
            writeNodeTags(edit, sourceId, tags)
            edit.putLong(revisionKey, revision + 1)
        }
        check(edit.commit())
    }

    internal fun reviewSources(): List<Pair<String, String>> = locked {
        val snapshot = preferences
        snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty().sorted().mapNotNull { id ->
            snapshot.getString(key(id, "name"), null)?.let { id to it.subscriptionNameOr("") }
        }
    }

    fun list(): List<StoredSubscription> = locked { readRecords(preferences) }

    internal fun <T> withRuntimeSnapshot(block: (RuntimeSnapshot) -> T): T = locked {
        block(RuntimeSnapshot(preferences))
    }

    internal inner class RuntimeSnapshot(private val values: SharedPreferences) {
        fun containsAll(ids: Set<String>): Boolean = values.getStringSet(KEY_IDS, null).orEmpty().containsAll(ids)
        // Legacy YAML overrides reference the original provider key literally, independent
        // of the interface language. Never persist this alias or use it for transfer identity.
        fun records(): List<StoredSubscription> = readRecords(values, includeNodes = false).map {
            if (it.name.isEmpty()) it.copy(name = UNNAMED_SUBSCRIPTION) else it
        }
        fun nodesById(id: String): Map<String, StoredNode> = indexRuntimeSubscriptionNodes(readNodeMetadata(id, values))
        fun payload(id: String): String = readPayload(id, values)
    }

    internal fun listWithRemoteStatus(
        includeNodes: Boolean,
        select: (StoredSubscription) -> Boolean = { true },
    ): List<Pair<StoredSubscription, Boolean>> = locked {
        val snapshot = preferences
        val startup = startupIndexes.get().takeIf { includeNodes }
        readRecords(snapshot, includeNodes, startup).mapNotNull { record ->
            if (!select(record)) return@mapNotNull null
            record to (runCatching { readUrl(record.id, snapshot) }.getOrNull()
                ?.startsWith("https://", ignoreCase = true) == true)
        }
    }

    private fun readRecords(snapshot: SharedPreferences, includeNodes: Boolean = true,
        startup: StartupIndexRead? = null, sortName: (StoredSubscription) -> String = { it.name }): List<StoredSubscription> =
        snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty()
            .mapNotNull { id -> readRecord(id, snapshot, includeNodes, startup) }
            .sortedByFoldedName(sortName)

    private fun readRecord(id: String, snapshot: SharedPreferences, includeNodes: Boolean,
        startup: StartupIndexRead? = null): StoredSubscription? {
        val name = snapshot.getString(key(id, "name"), null) ?: return null
        val format = snapshot.getString(key(id, "format"), null)
            ?.let { runCatching { SubscriptionFormat.valueOf(it) }.getOrNull() }
            ?: return null
        val options = readOptions(id, snapshot)
        return StoredSubscription(
            id = id,
            name = name.subscriptionNameOr(""),
            nodeCount = snapshot.getInt(key(id, "nodes"), 0),
            format = format,
            // As the provider listed them; pages that need another order sort for themselves.
            nodes = if (includeNodes) readNodeMetadata(id, snapshot, startup) else emptyList(),
            hasPayload = payloadFile(id, snapshot).isFile,
            usage = SubscriptionUsage.decode(snapshot.getString(key(id, "usage"), null))?.let {
                if (snapshot.getBoolean(key(id, "incomplete_counters"), false)) it.copy(incompleteCounters = true) else it
            },
            updatedAtMillis = snapshot.getLong(key(id, "updated_at"), 0L).takeIf { it > 0L },
            position = snapshot.getInt(key(id, "position"), -1).takeIf { it >= 0 },
            options = options ?: SubscriptionOptions.DEFAULT,
            optionsUnreadable = options == null,
            optionsRevision = optionsRevision(id, snapshot),
            localCadenceName = snapshot.getString(key(id, "local_cadence"), null),
            manualNode = snapshot.getBoolean(key(id, "manual_node"), false),
            updateIntervalHours = snapshot.getInt(key(id, "update_interval_hours"), 0).takeIf { it > 0 },
        )
    }

    /** Provider-declared quota and refresh interval; neither is secret nor an endpoint. */
    fun recordRemoteMetadata(id: String, usage: SubscriptionUsage?, updateIntervalHours: Int?,
        expectedRevision: String? = null, coroutine: CoroutineContext = EmptyCoroutineContext) = locked {
        expectedRevision?.let { requireRevision(id, it) }
        coroutine.ensureActive()
        if (id !in preferences.getStringSet(KEY_IDS, emptySet()).orEmpty()) return@locked
        val editor = preferences.edit()
        writeRemoteMetadata(editor, id, SubscriptionRemoteMetadata(usage, updateIntervalHours))
        check(editor.commit()) { "Unable to persist subscription metadata" }
    }

    private fun writeRemoteMetadata(editor: SharedPreferences.Editor, id: String, metadata: SubscriptionRemoteMetadata) {
        if (metadata.usage != null) editor.putString(key(id, "usage"), metadata.usage.encode()) else editor.remove(key(id, "usage"))
        if (metadata.usage?.incompleteCounters == true) editor.putBoolean(key(id, "incomplete_counters"), true)
        else editor.remove(key(id, "incomplete_counters"))
        if (metadata.updateIntervalHours != null) {
            editor.putInt(key(id, "update_interval_hours"), metadata.updateIntervalHours)
        } else {
            editor.remove(key(id, "update_interval_hours"))
        }
    }

    internal class QuotaSnapshot(val id: String, val source: String, val version: String, val usage: String?, val epoch: String,
        val options: SubscriptionOptions, val optionsRevision: String?)

    internal fun quotaSnapshot(id: String): QuotaSnapshot = locked {
        val data = preferences
        check(id in data.getStringSet(KEY_IDS, emptySet()).orEmpty())
        QuotaSnapshot(id, readUrl(id, data), data.getString(key(id, "url"), null)!!,
            data.getString(key(id, "usage"), null), ProfileStorage.restoreEpoch(appContext),
            readOptions(id, data) ?: SubscriptionOptions.DEFAULT, optionsRevision(id, data))
    }

    internal fun saveQuota(expected: QuotaSnapshot, usage: SubscriptionUsage, coroutine: CoroutineContext) = locked {
        val data = preferences
        val id = expected.id
        check(expected.epoch == ProfileStorage.restoreEpoch(appContext)) { "订阅已变化，请重新预览" }
        check(optionsRevision(id, data) == expected.optionsRevision)
        check(data.getString(key(id, "url"), null) == expected.version && data.getString(key(id, "usage"), null) == expected.usage)
        coroutine.ensureActive()
        check(!usage.incompleteCounters)
        check(data.edit().putString(key(id, "usage"), usage.encode()).remove(key(id, "incomplete_counters")).commit())
    }

    internal fun cycleDay(id: String): Int = locked { preferences.getInt(key(id, "cycle_day"), 0) }

    internal fun setCycleDay(id: String, day: Int) = locked {
        require(day in 0..31)
        check(id in preferences.getStringSet(KEY_IDS, emptySet()).orEmpty())
        check(preferences.edit().putInt(key(id, "cycle_day"), day).commit())
    }

    internal data class SourceAlerts(val epoch: String, val enabled: Boolean)

    internal fun readAlerts(id: String): SourceAlerts = locked {
        val snapshot = preferences
        check(id in snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty())
        SourceAlerts(ProfileStorage.restoreEpoch(appContext), snapshot.getBoolean(key(id, "local_alerts"), false))
    }

    internal fun saveAlerts(before: Map<String, SourceAlerts>, enabled: Set<String>) = locked {
        require(before.keys.containsAll(enabled))
        val edit = preferences.edit()
        for ((id, expected) in before) {
            check(readAlerts(id) == expected)
            if (expected.enabled == (id in enabled)) continue
            edit.putBoolean(key(id, "local_alerts"), id in enabled)
            if (id !in enabled) edit.remove(key(id, "last_alert"))
        }
        check(edit.commit())
    }

    private fun optionsRevision(id: String, snapshot: SharedPreferences): String? = try {
        snapshot.getString(key(id, "options_revision"), null)
    } catch (_: ClassCastException) {
        null
    }

    // Missing settings are normal. An unreadable envelope must not enable a network path or
    // prevent loading the catalog. Retain the original bytes until an explicit repair.
    private fun readOptions(id: String, snapshot: SharedPreferences): SubscriptionOptions? = try {
        if (snapshot.contains(key(id, "options_revision")) && optionsRevision(id, snapshot) == null) {
            null
        } else {
            val base = snapshot.getString(key(id, "options"), null)?.let {
                val bytes = secretBox.decrypt(it, "$id:options:v1".encodeToByteArray())
                SubscriptionOptions.decode(bytes.decodeToString(throwOnInvalidSequence = true))
            } ?: SubscriptionOptions.DEFAULT
            snapshot.getString(key(id, "node_options"), null)?.let {
                val bytes = secretBox.decrypt(it, "$id:node-options:v1".encodeToByteArray())
                base.withNodeOptions(bytes.decodeToString(throwOnInvalidSequence = true))
            } ?: base
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun writeOptions(edit: SharedPreferences.Editor, id: String, options: SubscriptionOptions): String {
        val box = if (options == SubscriptionOptions.DEFAULT) null else
            secretBox.encrypt(options.encode().encodeToByteArray(), "$id:options:v1".encodeToByteArray())
        val revision = UUID.randomUUID().toString()
        // Keep the old envelope readable by previous versions. These edits never travel with a link.
        val nodes = options.encodeNodeOptions()?.let {
            secretBox.encrypt(it.encodeToByteArray(), "$id:node-options:v1".encodeToByteArray())
        }
        edit.putString(key(id, "node_options"), nodes)
        edit.putString(key(id, "options"), box).putString(key(id, "options_revision"), revision)
        return revision
    }

    internal class OptionsEditor(
        val epoch: String, val generation: String?, val revision: String?, val options: SubscriptionOptions,
        val unreadable: Boolean = false, val nodeNames: List<String> = emptyList(),
    )

    internal fun optionsEditor(id: String): OptionsEditor = locked {
        val p = preferences
        check(id in p.getStringSet(KEY_IDS, null).orEmpty()) { "订阅不存在" }
        val options = readOptions(id, p)
        OptionsEditor(ProfileStorage.restoreEpoch(appContext), p.getString(key(id, "payload_generation"), null),
            optionsRevision(id, p), options ?: SubscriptionOptions.DEFAULT, options == null,
            readNodeMetadata(id, p).map(StoredNode::name))
    }

    internal fun saveOptions(id: String, initial: OptionsEditor, next: SubscriptionOptions) = locked {
        val p = preferences
        check(id in p.getStringSet(KEY_IDS, null).orEmpty() && ProfileStorage.restoreEpoch(appContext) == initial.epoch &&
            p.getString(key(id, "payload_generation"), null) == initial.generation &&
            optionsRevision(id, p) == initial.revision &&
            readOptions(id, p) == initial.options.takeUnless { initial.unreadable }) { "订阅已变化，请重新打开" }
        val edit = p.edit()
        writeOptions(edit, id, next)
        check(edit.commit()) { "未能保存" }
    }

    internal fun saveOrder(ids: List<String>, expected: List<String>? = null) = locked {
        val p = preferences
        val active = p.getStringSet(KEY_IDS, null).orEmpty()
        check(ids.size == ids.toSet().size && active.containsAll(ids))
        if (expected != null) {
            check(active.size == ids.size && expected.toSet() == active)
            check(expected.sortedBy { p.getInt(key(it, "position"), Int.MAX_VALUE) } == expected)
        }
        val edit = p.edit()
        ids.forEachIndexed { index, id -> edit.putInt(key(id, "position"), index) }
        check(edit.commit()) { "未能保存" }
    }

    internal fun saveSourcePolicy(id: String, epoch: String, cadence: SourceCadence, nextCadence: SourceCadence,
        alerts: Boolean, nextAlerts: Boolean) = locked {
        val snapshot = preferences
        check(readCadence(id) == (epoch to cadence) && readAlerts(id) == SourceAlerts(epoch, alerts))
        val edit = snapshot.edit().putString(key(id, "local_cadence"), nextCadence.name)
            .putBoolean(key(id, "local_alerts"), nextAlerts)
        if (!nextAlerts) edit.remove(key(id, "last_alert"))
        check(edit.commit()) { "未能保存" }
    }

    /** Retain no history: one opaque state per opted-in source; posting failure leaves it pending. */
    internal fun deliverSourceAlerts(now: Long, post: (String, SubscriptionAlert) -> Boolean) = locked {
        val snapshot = preferences
        for (id in snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty()) {
            if (!snapshot.getBoolean(key(id, "local_alerts"), false)) continue
            val usage = SubscriptionUsage.decode(snapshot.getString(key(id, "usage"), null)) ?: continue
            // Legacy four-field usage encoding omits the local incompleteness companion.
            val used = if (snapshot.getBoolean(key(id, "incomplete_counters"), false)) -1L else usage.usedBytes
            val alert = SubscriptionAlert.evaluate(used, usage.totalBytes, usage.expireAtMillis, now)
            val last = key(id, "last_alert")
            val before = snapshot.getString(last, null)
            val after = alert.deliver(before) { notice -> post(id, notice) }
            if (after != before) check(snapshot.edit().putString(last, after).commit())
        }
    }

    internal fun readCadence(id: String): Pair<String, SourceCadence> = locked {
        val snapshot = preferences
        check(id in snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty()) { "订阅不存在" }
        ProfileStorage.restoreEpoch(appContext) to SourceCadence.stored(snapshot.getString(key(id, "local_cadence"), null))
    }

    internal fun readCadenceMetadata(id: String): SourceCadenceMetadata = locked {
        val snapshot = preferences
        check(id in snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty()) { "订阅不存在" }
        SourceCadenceMetadata(
            snapshot.getLong(key(id, "updated_at"), 0L).takeIf { it > 0L },
            snapshot.getInt(key(id, "update_interval_hours"), 0).takeIf { it > 0 },
        )
    }

    internal fun schedulerHours(global: Int): Int = locked {
        val snapshot = preferences
        val ids = snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty().asSequence()
        fun cadence(id: String) = SourceCadence.stored(snapshot.getString(key(id, "local_cadence"), null))
        fun suggested(id: String) = snapshot.getInt(key(id, "update_interval_hours"), 0)
        if (ids.none { ProfileUpdateInterval.valid(suggested(it)) }) {
            SourceCadence.schedulerHours(global, ids.map(::cadence))
        } else {
            SourceCadence.sharedHours(global, ids.map { cadence(it).effective(global, suggested(it)) })
        }
    }

    internal fun dueForScheduledRefresh(id: String, now: Long, globalHours: Int): Boolean = locked {
        val record = readIndexedRecord(id, preferences, includeNodes = false) ?: return@locked false
        record.dueForScheduledRefresh(now, globalHours)
    }

    fun get(id: String): StoredSubscription? = locked { readIndexedRecord(id, preferences) }

    private fun readIndexedRecord(
        id: String, snapshot: SharedPreferences, includeNodes: Boolean = true,
    ): StoredSubscription? {
        if (id !in snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty()) return null
        return readRecord(id, snapshot, includeNodes)
    }

    @SuppressLint("UseKtx") // commit() is required here because rename must report persistence failure.
    fun rename(id: String, name: String, coroutine: CoroutineContext = EmptyCoroutineContext): StoredSubscription {
        locked {
            val snapshot = preferences
            val record = readIndexedRecord(id, snapshot) ?: throw NoSuchElementException("订阅不存在")
            val normalizedName = normalizeName(name)
            coroutine.ensureActive()
            check(
                snapshot.edit()
                    .putString(key(id, "name"), normalizedName)
                    .commit(),
            ) { "Unable to rename encrypted subscription" }
            return record.copy(name = normalizedName)
        }
    }

    /** The journal protects the disk edit. Undo keeps only this source's encrypted files in RAM. */
    internal class Deleted(val id: String, val fields: Map<String, *>, val files: Map<File, ByteArray>) {
        fun clear() = files.values.forEach { it.fill(0) }
    }

    internal fun captureDeleted(id: String): Deleted = locked {
        val p = preferences
        check(id in p.getStringSet(KEY_IDS, null).orEmpty())
        val files = (historyFiles(id, p) + payloadFile(id, p)).distinct().filter(File::isFile)
        val fields = p.all.filterKeys { it.startsWith(key(id, "")) }
        Deleted(id, fields, files.associateWith { it.readBytes() })
    }

    /** Called under the profile journal, so a failed write also rolls back staged files. */
    internal fun restoreDeleted(value: Deleted) = locked {
        val p = preferences
        val ids = p.getStringSet(KEY_IDS, null).orEmpty()
        check(value.id !in ids)
        val editor = p.edit().putStringSet(KEY_IDS, ids + value.id)
        for ((name, field) in value.fields) {
            when (field) {
                is String -> editor.putString(name, field)
                is Int -> editor.putInt(name, field)
                is Boolean -> editor.putBoolean(name, field)
                is Long -> editor.putLong(name, field)
                else -> error("无法读取此订阅设置")
            }
        }
        // Invalidate any download or editor that started before the deletion.
        editor.putString(key(value.id, "options_revision"), UUID.randomUUID().toString())
        for ((file, bytes) in value.files) {
            check(file.parentFile == payloadDirectory && file.createNewFile())
            FileOutputStream(file).use {
                it.write(bytes)
                it.fd.sync()
            }
        }
        check(editor.commit()) { "未能保存" }
    }

    fun delete(id: String): StoredSubscription {
        locked {
            val snapshot = preferences
            val record = readIndexedRecord(id, snapshot) ?: throw NoSuchElementException("订阅不存在")
            val payload = payloadFile(id, snapshot)
            val saved = historyFiles(id, snapshot)

            val ids = snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty().toMutableSet()
            ids.remove(id)
            val editor = snapshot.edit().putStringSet(KEY_IDS, ids)
            STORED_FIELDS.forEach { field -> editor.remove(key(id, field)) }
            check(editor.commit()) { "Unable to delete encrypted subscription metadata" }
            // Readers hold the same lock. Until the index commits, the old payload stays readable.
            // An interrupted cleanup leaves only an unreachable encrypted file, never a dangling index.
            payload.delete()
            saved.filterNot { it == payload }.forEach { it.delete() }
            return record
        }
    }

    /**
     * The URL is decrypted only for a network update or an explicitly opened, transient editor.
     */
    fun readUrl(id: String): String = locked { readUrl(id, preferences) }

    private fun readUrl(id: String, snapshot: SharedPreferences): String {
        val encrypted = snapshot.getString(key(id, "url"), null)
            ?: throw NoSuchElementException("Subscription not found")
        return secretBox.decrypt(encrypted, id.toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8)
    }

    internal data class CheckpointDetails(val savedAtMillis: Long, val nodeCount: Int)
    internal data class HistoricalCheckpoint(val generation: String, val details: CheckpointDetails?)
    internal data class CheckpointState(val epoch: String, val generation: String,
        val history: List<HistoricalCheckpoint>, val previous: String? = null) {
        val checkpoint get() = history.firstOrNull()?.generation
        val details get() = history.firstOrNull()?.details
    }

    // Both slots use identical envelopes; promotion must not require decrypting optional metadata.
    private data class SavedCheckpoint(val generation: String, val nodes: String?, val info: String?)

    private fun optionalCheckpointValue(id: String, field: String, snapshot: SharedPreferences): String? =
        try { snapshot.getString(key(id, field), null) } catch (_: ClassCastException) { null }

    private fun checkpointDetails(id: String, generation: String, box: String?): CheckpointDetails? {
        return try {
            box ?: return null
            val bytes = secretBox.decrypt(box, "$id:checkpoint-info:v1:$generation".toByteArray(Charsets.UTF_8))
            if (bytes.size != 12) return null
            val buffer = ByteBuffer.wrap(bytes)
            CheckpointDetails(buffer.long, buffer.int).takeIf { it.savedAtMillis > 0 && it.nodeCount >= 0 }
        } catch (_: Exception) { null }
    }

    internal fun checkpointState(id: String): CheckpointState = locked {
        val snapshot = preferences
        require(id in snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty() && payloadFile(id, snapshot).isFile)
        CheckpointState(ProfileStorage.restoreEpoch(appContext),
            snapshot.getString(key(id, "payload_generation"), null) ?: "legacy",
            checkpointSlots(id, snapshot).map { (slot, generation) ->
                HistoricalCheckpoint(generation, checkpointDetails(id, generation,
                    optionalCheckpointValue(id, "${slot}_info", snapshot)))
            }, previousSlot(id, snapshot)?.let { "previous:" + it.second })
    }

    // keep saves the active generation. Otherwise remove only the explicitly selected pin.
    internal fun changeCheckpoint(id: String, expected: CheckpointState, keep: Boolean,
        removeGeneration: String? = expected.checkpoint): CheckpointState = locked {
        val snapshot = preferences
        check(checkpointState(id) == expected) { "订阅已变化，请重新打开" }
        val active = payloadFile(id, snapshot)
        val old = checkpointSlots(id, snapshot).map { (slot, generation) ->
            SavedCheckpoint(generation, optionalCheckpointValue(id, "${slot}_nodes", snapshot),
                optionalCheckpointValue(id, "${slot}_info", snapshot))
        }
        val next = if (keep) {
            val nodes = readNodeMetadata(id, snapshot)
            check(nodes.isNotEmpty() && nodes.size == snapshot.getInt(key(id, "nodes"), -1)) { "节点索引无法完整读取" }
            val generation = expected.generation
            val caption = ByteBuffer.allocate(12).putLong(System.currentTimeMillis()).putInt(nodes.size).array()
            val info = secretBox.encrypt(caption, "$id:checkpoint-info:v1:$generation".toByteArray(Charsets.UTF_8))
            val index = nodes.joinToString("\n", transform = ::encodeStoredSubscriptionNode)
            val newPin = SavedCheckpoint(generation, bindCheckpointIndex(id, generation, active.readBytes(), index), info)
            // A legacy installation may have one unbound pin. Do not promote it into a
            // two-version history without first authenticating and binding the existing bytes.
            val earlier = old.firstOrNull { it.generation != generation }
                ?.let { checkNotNull(rebindLegacyCheckpoint(id, it)) { "已有恢复点无法读取" } }
            listOfNotNull(newPin, earlier)
        } else old.filterNot { it.generation == removeGeneration }
        val edit = snapshot.edit()
        CHECKPOINT_SLOTS.forEachIndexed { index, slot -> writeCheckpoint(edit, id, slot, next.getOrNull(index)) }
        check(edit.commit()) { "恢复点写入失败" }
        val retained = next.mapTo(mutableSetOf()) { it.generation }
        old.filterNot { it.generation in retained }.forEach {
            val file = checkpointFile(id, it.generation)
            if (file != active && it.generation != previousSlot(id, snapshot)?.second) file.delete()
        }
        expected.copy(history = next.map { HistoricalCheckpoint(it.generation, checkpointDetails(id, it.generation, it.info)) })
    }

    private fun writeCheckpoint(edit: SharedPreferences.Editor, id: String, slot: String, pin: SavedCheckpoint?) {
        edit.putString(key(id, "${slot}_generation"), pin?.generation)
            .putString(key(id, "${slot}_nodes"), pin?.nodes)
            .putString(key(id, "${slot}_info"), pin?.info)
    }

    /** Optional history must not prevent opening, updating or deleting the active record. */
    private fun checkpointSlots(id: String, snapshot: SharedPreferences): List<Pair<String, String>> =
        CHECKPOINT_SLOTS.mapNotNull { slot ->
            optionalCheckpointValue(id, "${slot}_generation", snapshot)
                ?.takeIf { it == "legacy" || GENERATION.matches(it) }?.let { slot to it }
        }.distinctBy { it.second }

    private fun previousSlot(id: String, snapshot: SharedPreferences): Pair<String, String>? =
        optionalCheckpointValue(id, "previous_generation", snapshot)
            ?.takeIf { it == "legacy" || GENERATION.matches(it) }?.let { PREVIOUS to it }

    private fun resolveCheckpoint(id: String, snapshot: SharedPreferences, token: String?): Pair<String, String> {
        val slot = if (token?.startsWith("previous:") == true) {
            previousSlot(id, snapshot)?.takeIf { token == "previous:" + it.second }
        } else checkpointSlots(id, snapshot).firstOrNull { token == null || it.second == token }
        return checkNotNull(slot) { "恢复点已变化，请重新预览" }
    }

    private fun historyFiles(id: String, snapshot: SharedPreferences) =
        checkpointFiles(id, snapshot) + listOfNotNull(previousSlot(id, snapshot)?.let { checkpointFile(id, it.second) })

    private fun checkpointFiles(id: String, snapshot: SharedPreferences): List<File> =
        checkpointSlots(id, snapshot).map { checkpointFile(id, it.second) }

    private fun checkpointFile(id: String, generation: String): File = if (generation == "legacy")
        File(payloadDirectory, "$id.enc") else File(payloadDirectory, payloadFileName(id, generation))

    private fun ciphertextDigest(encrypted: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(encrypted).joinToString("") { "%02x".format(it) }

    private fun bindCheckpointIndex(id: String, generation: String, encrypted: ByteArray, index: String): String =
        "v2:" + secretBox.encrypt((ciphertextDigest(encrypted) + "\n" + index).toByteArray(Charsets.UTF_8),
            "$id:checkpoint-nodes:v2:$generation".toByteArray(Charsets.UTF_8))

    private fun rebindLegacyCheckpoint(id: String, pin: SavedCheckpoint): SavedCheckpoint? {
        val box = pin.nodes ?: return null
        if (box.startsWith("v2:")) return pin
        return try {
            val index = secretBox.decrypt(box, "$id:nodes".toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8)
            if (decodeCheckpointNodes(index).isEmpty()) return null
            val encrypted = checkpointFile(id, pin.generation).readBytes()
            // This validates the legacy envelope, but cannot recover missing original
            // evidence about which historical bytes were saved before this format existed.
            secretBox.decrypt(encrypted.toString(Charsets.UTF_8), "$id:payload".toByteArray(Charsets.UTF_8))
            pin.copy(nodes = bindCheckpointIndex(id, pin.generation, encrypted, index))
        } catch (_: Exception) { null }
    }

    private fun decodeCheckpointNodes(index: String): List<StoredNode> =
        index.lineSequence().map { checkNotNull(decodeStoredSubscriptionNode(it)) }.toList()

    private fun checkpointNodes(id: String, snapshot: SharedPreferences, slot: Pair<String, String>,
        encrypted: ByteArray): List<StoredNode> {
        val (name, generation) = slot
        val box = checkNotNull(optionalCheckpointValue(id, "${name}_nodes", snapshot)) { "恢复点节点索引不完整" }
        val index = if (box.startsWith("v2:")) {
            val bound = secretBox.decrypt(box.removePrefix("v2:"),
                "$id:checkpoint-nodes:v2:$generation".toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8)
            check(bound.substringBefore('\n', "") == ciphertextDigest(encrypted)) { "恢复点内容已损坏" }
            bound.substringAfter('\n')
        } else secretBox.decrypt(box, "$id:nodes".toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8)
        return decodeCheckpointNodes(index)
    }

    internal class CheckpointPreview(val snapshot: StoredSubscriptionSnapshot, val payload: String,
        val generation: String, val historicalNodes: List<StoredNode>)

    internal fun readCheckpoint(id: String, generation: String? = null): CheckpointPreview = locked {
        val snapshot = preferences
        val slot = resolveCheckpoint(id, snapshot, generation)
        val encrypted = checkpointFile(id, slot.second).readBytes()
        val nodes = checkpointNodes(id, snapshot, slot, encrypted)
        val payload = secretBox.decrypt(encrypted.toString(Charsets.UTF_8),
            "$id:payload".toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8)
        CheckpointPreview(readForUpdate(id, snapshot), payload, generation ?: slot.second, nodes)
    }

    fun readPayload(id: String): String = locked { readPayload(id, preferences) }

    private fun readPayload(id: String, snapshot: SharedPreferences): String {
        val encrypted = payloadFile(id, snapshot).takeIf(File::isFile)?.readText(Charsets.UTF_8)
            ?: throw NoSuchElementException("订阅内容不存在，请重新导入")
        return secretBox.decrypt(encrypted, "$id:payload".toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8)
    }

    private fun writePayloadCandidate(
        id: String,
        generation: String,
        encryptedPayload: String,
    ): File {
        val destination = File(payloadDirectory, payloadFileName(id, generation))
        val pending = File(payloadDirectory, "$id.$generation.pending")
        try {
            FileOutputStream(pending).use { output ->
                output.write(encryptedPayload.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            check(pending.renameTo(destination)) { "Unable to persist encrypted subscription payload" }
            return destination
        } catch (error: Exception) {
            pending.delete()
            throw error
        }
    }

    private fun payloadFile(id: String, snapshot: SharedPreferences = preferences): File {
        val generation = snapshot.getString(key(id, "payload_generation"), null)
        return File(
            payloadDirectory,
            generation?.let { payloadFileName(id, it) } ?: "$id.enc",
        )
    }

    private fun payloadFileName(id: String, generation: String) = "$id.$generation.enc"

    private fun encryptNodeMetadata(id: String, nodes: List<StoredNode>): String =
        secretBox.encrypt(
            plaintext = nodes.joinToString("\n", transform = ::encodeStoredSubscriptionNode)
                .toByteArray(Charsets.UTF_8),
            associatedData = "$id:nodes".toByteArray(Charsets.UTF_8),
        )

    private fun readNodeMetadata(id: String, snapshot: SharedPreferences = preferences,
        startup: StartupIndexRead? = null,
        encrypted: String? = snapshot.getString(key(id, "node_metadata_encrypted"), null)): List<StoredNode> {
        if (encrypted != null) {
            startup?.take(this, id, encrypted)?.let { return it }
            return runCatching {
                secretBox.decrypt(
                    envelope = encrypted,
                    associatedData = "$id:nodes".toByteArray(Charsets.UTF_8),
                ).toString(Charsets.UTF_8)
                    .lineSequence()
                    .filter(String::isNotBlank)
                    .mapNotNull(::decodeStoredSubscriptionNode)
                    .toList()
            }.getOrDefault(emptyList())
        }
        // Read the legacy plaintext field only long enough to migrate an older install.
        return snapshot.getStringSet(key(id, "node_metadata"), emptySet())
            .orEmpty()
            .mapNotNull(::decodeStoredSubscriptionNode)
    }

    private fun migrateLegacyNodeMetadata(snapshot: SharedPreferences): Boolean {
        var migrated = false
        snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty().forEach { id ->
            if (snapshot.contains(key(id, "node_metadata_encrypted"))) return@forEach
            val legacy = snapshot.getStringSet(key(id, "node_metadata"), emptySet())
                .orEmpty()
                .mapNotNull(::decodeStoredSubscriptionNode)
            if (legacy.isEmpty()) return@forEach
            runCatching {
                if (snapshot.edit()
                        .putString(key(id, "node_metadata_encrypted"), encryptNodeMetadata(id, legacy))
                        .remove(key(id, "node_metadata"))
                        .commit()
                ) {
                    migrated = true
                }
            }
        }
        return migrated
    }

    /** Rebuild a missing/old UI index from the retained encrypted source; never fetch or delete. */
    private fun repairNodeIndexes(snapshot: SharedPreferences) {
        var parser: SubscriptionPayloadParser? = null
        val startup = startupIndexes.get()
        snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty().forEach { id ->
            val envelope = snapshot.getString(key(id, "node_metadata_encrypted"), null)
            val current = snapshot.getInt(key(id, "node_index_version"), 0) == NODE_INDEX_VERSION
            val receipt = envelope?.takeIf { current }?.let { IndexReceipt.of(it, snapshot.getInt(key(id, "nodes"), 0)) }
            // Every screen, job and service opens its own store. Nothing changed in an index that
            // another one in this process already opened; startup still wants the decoded rows.
            if (startup == null && receipt != null && checkedIndexes[id] == receipt) return@forEach
            val previous = readNodeMetadata(id, snapshot, encrypted = envelope)
            if (current && previous.size == snapshot.getInt(key(id, "nodes"), 0) && previous.isNotEmpty()) {
                if (envelope != null) startup?.remember(this, id, envelope, previous)
                if (receipt != null) checkedIndexes[id] = receipt
                return@forEach
            }
            runCatching {
                val parsed = (parser ?: SubscriptionPayloadParser().also { parser = it }).parse(readPayload(id, snapshot))
                check(parsed.nodes.isNotEmpty())
                val remaining = LegacyNodeIdIndex(YamlNodeName::legacyEquivalent)
                previous.forEach { remaining.add(it.id, it.name, it.protocol) }
                val occurrences = mutableMapOf<String, Int>()
                val ids by lazy(LazyThreadSafetyMode.NONE) { MessageDigest.getInstance("SHA-256") }
                val nodes = parsed.nodes.map { node ->
                    val fingerprint = nodeKey(node.name, node.protocol)
                    val occurrence = occurrences.getOrDefault(fingerprint, 0)
                    occurrences[fingerprint] = occurrence + 1
                    val oldId = remaining.take(node.name, node.protocol)
                    StoredNode(oldId ?: subscriptionNodeId(ids, fingerprint, occurrence), node.name, node.protocol)
                }
                check(snapshot.edit()
                    .putString(key(id, "node_metadata_encrypted"), encryptNodeMetadata(id, nodes))
                    .putInt(key(id, "nodes"), nodes.size)
                    .putInt(key(id, "node_index_version"), NODE_INDEX_VERSION)
                    .commit())
            }
            // Keep both the payload and any old index on error; a transient Keystore failure
            // must not erase a subscription. The next store construction retries recovery.
        }
    }

    private fun cleanPayloadDirectory(directory: File, snapshot: SharedPreferences) {
        val ids = snapshot.getStringSet(KEY_IDS, emptySet()).orEmpty()
        val files = directory.listFiles().orEmpty()
        if (files.isEmpty()) return
        // Older versions moved the active file before committing deletion. Recover that move
        // if the index still refers to the subscription; never discard its only encrypted copy.
        var recovered = false
        for (file in files) {
            if (file.extension != DELETED_PAYLOAD_EXTENSION) continue
            val id = file.name.removeSuffix(".$DELETED_PAYLOAD_EXTENSION")
            if (id in ids) {
                val target = payloadFile(id, snapshot)
                if (!target.exists()) {
                    check(file.renameTo(target)) { "Unable to recover interrupted subscription deletion" }
                    recovered = true
                }
            }
        }
        val referencedFiles = referencedPayloadNames(snapshot)
        val remaining = if (recovered) directory.listFiles().orEmpty() else files
        for (file in remaining) {
            if (
                (file.extension == DELETED_PAYLOAD_EXTENSION && file.name.removeSuffix(".$DELETED_PAYLOAD_EXTENSION") !in ids) ||
                file.extension == PENDING_PAYLOAD_EXTENSION ||
                (file.extension == ENCRYPTED_PAYLOAD_EXTENSION && file.name !in referencedFiles)
            ) {
                file.delete()
            }
        }
    }

    private fun referencedPayloadNames(current: SharedPreferences = preferences): Set<String> {
        return buildSet {
            for (id in current.getStringSet(KEY_IDS, emptySet()).orEmpty()) {
                add(payloadFile(id, current).name)
                historyFiles(id, current).forEach { add(it.name) }
            }
        }
    }

    private fun nodeKey(name: String, protocol: String) =
        "${protocol.lowercase()}\u0000$name"

    private fun key(id: String, field: String) = "subscription.$id.$field"

    private fun normalizeName(name: String): String =
        LocalSubscriptionNameLimit.truncate(name.trim()).trimEnd().subscriptionNameOr("")

    private companion object {
        // UI, import worker and VPN service construct different instances in the same process.
        // A per-instance @Synchronized method does not protect against constructor cleanup.
        val STORE_LOCK = Any()
        // Guarded by STORE_LOCK.
        var lockDepth = 0
        val checkedIndexes = HashMap<String, IndexReceipt>()
        val TRANSFER_ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        const val LOCK_FILE = "subscriptions.lock"
        val GENERATION = Regex("[a-f0-9]{32}")
        const val PREVIOUS = "previous"
        val CHECKPOINT_SLOTS = listOf("checkpoint", "checkpoint_older")
        const val NODE_INDEX_VERSION = 3
        const val PREFERENCES_NAME = "encrypted_subscriptions_v1"
        const val KEY_IDS = "subscription.ids"
        const val PAYLOAD_DIRECTORY = "subscriptions"
        const val DELETED_PAYLOAD_EXTENSION = "deleted"
        const val PENDING_PAYLOAD_EXTENSION = "pending"
        const val ENCRYPTED_PAYLOAD_EXTENSION = "enc"
        val STORED_FIELDS = listOf(
            "name",
            "url",
            "nodes",
            "format",
            "node_metadata",
            "node_metadata_encrypted",
            "node_index_version",
            "payload_generation",
            "import_counts",
            "usage",
            "cycle_day",
            "updated_at",
            "update_interval_hours",
            "local_cadence",
            "local_alerts",
            "last_alert",
            "manual_node",
            "local_node_tags",
            "local_tag_revision",
            "previous_tags",
            "incomplete_counters",
            "options",
            "options_revision",
            "node_options",
            "position",
        ) + (CHECKPOINT_SLOTS + PREVIOUS).flatMap { slot -> listOf("${slot}_generation", "${slot}_nodes", "${slot}_info") }
    }
}

/**
 * Identifies the entire observed encrypted index without keeping ciphertext in the cache.
 * A same-length middle-byte corruption must not reuse a prior successful authentication.
 */
internal data class IndexReceipt(val length: Int, val digest: String, val nodes: Int) {
    companion object {
        fun of(envelope: String, nodes: Int): IndexReceipt {
            val hash = MessageDigest.getInstance("SHA-256")
            // Include even malformed UTF-16 code units exactly, without a full envelope copy.
            val bytes = ByteArray(minOf(envelope.length, 2048) * 2)
            var offset = 0
            while (offset < envelope.length) {
                val count = minOf(bytes.size / 2, envelope.length - offset)
                for (index in 0 until count) {
                    val code = envelope[offset + index].code
                    bytes[index * 2] = (code ushr 8).toByte()
                    bytes[index * 2 + 1] = code.toByte()
                }
                hash.update(bytes, 0, count * 2)
                offset += count
            }
            return IndexReceipt(envelope.length, hash.digest().toHexString(), nodes)
        }
    }
}

/** Keep the existing stable export order without reading/sorting metadata for unselected sources. */
internal fun selectedTransferRecords(index: Set<String>, selected: Set<String>, read: (String) -> StoredSubscription?): List<StoredSubscription> {
    val allowed = SubscriptionShareSelection.validate(index, selected)
    val records = ArrayList<StoredSubscription>(allowed.size)
    for (id in index) {
        if (id in allowed) records += requireNotNull(read(id)) { "所选订阅已变化，请重新选择" }
    }
    return records.sortedByFoldedName { it.name.toTransferName() }
}

/** One import may match several subscriptions with the same label but different source URLs. */
internal class TransferSourceLookup<T : Any>(
    private val named: Map<String, List<T>>, private val source: (T) -> String,
) {
    // Only touched names are indexed. A null value means ambiguity, not an absent source.
    private val indexed = mutableMapOf<String, Map<String, T?>>()
    fun match(name: String, address: String): T? {
        val bucket = named[name] ?: return null
        val entries = indexed.getOrPut(name) {
            buildMap {
                for (record in bucket) {
                    val url = source(record)
                    put(url, if (containsKey(url)) null else record)
                }
            }
        }
        val record = entries[address]
        check(record != null || address !in entries) { "存在多个同名同来源订阅，请先明确同步目标" }
        return record
    }
}
