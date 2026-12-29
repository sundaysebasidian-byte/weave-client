package io.weave.client.subscription

import io.weave.client.subscription.convert.OpenVpnAccount
import io.weave.client.subscription.convert.OpenVpnReader
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.weave.client.data.ProfileStorage
import io.weave.client.data.StaleProfileEditor
import io.weave.client.data.utf8SizeUpTo
import io.weave.client.domain.EditableSubscription
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.SkippedNodeNotice
import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionQuota
import io.weave.client.domain.SubscriptionSourceKind
import io.weave.client.subscription.convert.SkippedNode
import io.weave.client.transfer.TransferSubscription
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

internal class ExistingFileSubscription : IllegalStateException()

internal class PreparedTransfer(val snapshot: SubscriptionTransferSnapshot, val entries: List<NewSubscriptionBatchEntry>)

class SubscriptionRepository(
    context: Context,
    fetcher: SafeSubscriptionFetcher? = null,
    private val parser: SubscriptionPayloadParser = SubscriptionPayloadParser(),
    private val store: SubscriptionSecretStore = SubscriptionSecretStore(context),
    private val localReader: LocalSubscriptionReader = LocalSubscriptionReader(),
    private val qrDecoder: QrSubscriptionDecoder = QrSubscriptionDecoder(),
) {
    // Subscription traffic follows the user's current system/VPN route.
    private val safeFetcher = fetcher ?: SafeSubscriptionFetcher(resolver = SubscriptionDNSResolver.forContext(context)::resolve)
    private fun preparationFor(transport: SafeSubscriptionFetcher) = SubscriptionPreparation(ClashProviderResolver(
        fetch = { transport.fetch(it, adaptMainSubscription = false) },
        fetchWithHeaders = { url, headers -> transport.fetch(url, adaptMainSubscription = false, headers = headers) },
    ), parser)
    private val preparation = preparationFor(safeFetcher)
    private val download = SubscriptionDownload(context.applicationContext, safeFetcher)
    private val appContext = context.applicationContext
    private val contentResolver = appContext.contentResolver
    private data class PendingUpdate(val preview: SubscriptionUpdatePreview, val revision: String,
        val name: String, val source: String, val prepared: PreparedSubscription, val diff: SubscriptionDiff,
        val expiresAtNanos: Long, val remoteMetadata: SubscriptionRemoteMetadata? = null, val localCheckpoint: String? = null)
    @Volatile private var pendingUpdate: PendingUpdate? = null
    private val reviewGate = Any()
    private var reviewGeneration = 0L
    private val migrationGate = MigrationRequestGate()
    private val migrationPreview = MigrationPreviewSession()
    private val clientSources = ClientSourceSession()
    private val migrationBatch = MigrationBatchSession()
    private val cmfaSource = CmfaDocumentsSource(contentResolver, localReader)

    suspend fun listCmfaSubscriptions(tree: Uri): ClientSourceCatalogue = withContext(Dispatchers.IO) {
        val ticket = beginMigration()
        try {
            val owner = currentCoroutineContext()
            val records = cmfaSource.catalogue(tree) { owner.ensureActive() }
            migrationGate.publish(ticket) { owner.ensureActive(); clientSources.prepare("CMFA", records) }
        }
        catch (error: SecurityException) { throw SubscriptionImportException("无法读取所选订阅文件") }
    }

    suspend fun listKaringSubscriptions(uri: Uri): ClientSourceCatalogue = withContext(Dispatchers.IO) {
        val ticket = beginMigration()
        try {
            val owner = currentCoroutineContext()
            val records = contentResolver.openInputStream(uri)?.use { KaringBackupSource().catalogue(it) { owner.ensureActive() } }
                ?: throw SubscriptionImportException("无法读取所选订阅文件")
            migrationGate.publish(ticket) { clientSources.prepare("Karing", records) }
        } catch (error: SecurityException) { throw SubscriptionImportException("无法读取所选订阅文件") }
    }

    suspend fun previewClientSourceSelection(token: String, selected: Set<String>): MigrationBatchPreview = withContext(Dispatchers.IO) {
        val (ticket, records) = migrationGate.begin {
            val records = clientSources.select(token, selected)
            migrationBatch.clear()
            records
        }
        val owner = currentCoroutineContext()
        var remaining = 20 * 1024 * 1024
        val prepared = records.map { record ->
            val payload = record.readOwned { owner.ensureActive() }
            remaining -= utf8SizeUpTo(payload, remaining)
                ?: throw SubscriptionImportException("订阅内容超过大小限制")
            val normalized = prepareRuntimePayload(payload, record.source)
            require(record.expectedNodes == null || record.expectedNodes == normalized.counts.imported) { "订阅规范化前后节点不一致，已停止保存" }
            PreparedSourceMigration(record.entry.name, record.source, normalized)
        }
        migrationGate.publish(ticket) { owner.ensureActive(); migrationBatch.prepare(prepared) }
    }

    suspend fun applyClientSourceSelection(
        token: String, onCommitted: (List<Subscription>) -> Unit = {},
    ): List<Subscription> = withContext(Dispatchers.IO) {
        val (ticket, records) = migrationGate.begin { migrationBatch.consume(token) }
        val saved = store.saveNewBatch(records.map { NewSubscriptionBatchEntry(it.name, it.source,
            it.prepared.first, it.prepared.second, it.prepared.counts) }, currentCoroutineContext())
        migrationGate.ifCurrent(ticket) { clientSources.clear() }
        saved.map { toDomain(it) }.also(onCommitted)
    }

    private fun beginMigration() = migrationGate.begin {
        clientSources.clear(); migrationBatch.clear(); migrationPreview.clear()
    }.first

    fun discardClientSources() { beginMigration() }

    private suspend fun readSelectedLocalFile(uri: Uri): String {
        currentCoroutineContext().ensureActive()
        return contentResolver.openInputStream(uri)?.use { localReader.readCancellable(it) }
            ?: throw SubscriptionImportException("无法读取所选订阅文件")
    }

    suspend fun previewMigrationFile(name: String, uri: Uri): MigrationPreview = withContext(Dispatchers.IO) {
        val ticket = beginMigration()
        val payload = readSelectedLocalFile(uri)
        val display = importedSubscriptionName(name, displayName(uri))
        val prepared = prepareRuntimePayload(payload, LOCAL_IMPORT_SOURCE)
        migrationGate.publish(ticket) { migrationPreview.prepare(display, LOCAL_IMPORT_SOURCE, prepared) }
    }

    suspend fun previewMigrationText(name: String, input: String): MigrationPreview = withContext(Dispatchers.IO) {
        val ticket = beginMigration()
        val value = input.trim()
        require(utf8SizeUpTo(value, MAX_INLINE_BYTES) != null) { "粘贴内容超过 5 MiB 限制" }
        if (qrDecoder.isRemoteLink(value)) {
            val link = qrDecoder.decode(value) as QrSubscriptionInput.RemoteUrl
            val fetched = safeFetcher.fetch(link.url)
            val source = remoteSource(link.url)
            val prepared = prepareRuntimePayload(fetched.body, fetched.finalUri.toString())
            migrationGate.publish(ticket) {
                migrationPreview.prepare(importedSubscriptionName(name, null), source, prepared, fetched.remoteMetadata)
            }
        } else {
            val prepared = prepareRuntimePayload(value, INLINE_IMPORT_SOURCE)
            migrationGate.publish(ticket) { migrationPreview.prepare(importedSubscriptionName(name, null), INLINE_IMPORT_SOURCE, prepared) }
        }
    }

    fun discardMigrationPreview() = discardClientSources()

    suspend fun applyMigrationPreview(
        token: String, onCommitted: (Subscription) -> Unit = {},
    ): Subscription = withContext(Dispatchers.IO) {
        val pending = migrationGate.begin { migrationPreview.consume(token) }.second
        val saved = store.save(pending.preview.name, pending.source, pending.prepared.first,
            pending.prepared.second, counts = pending.prepared.counts, remoteMetadata = pending.remoteMetadata,
            coroutine = currentCoroutineContext())
        toDomain(saved, skipped = pending.prepared.skipped).also(onCommitted)
    }

    suspend fun previewRemote(id: String, name: String, rawUrl: String, expectedEpoch: String? = null):
        SubscriptionUpdatePreview = withContext(Dispatchers.IO) {
        val generation = beginReview()
        val snapshot = if (expectedEpoch == null) store.readForUpdate(id) else
            ProfileStorage.withCurrentEpoch(appContext, expectedEpoch) { store.readForUpdate(id) }
        if (expectedEpoch != null) check(snapshot.record.name == name) { "订阅已变化，请重新打开" }
        downloadReview(snapshot, name, rawUrl, generation)
    }

    private suspend fun downloadUpdate(snapshot: StoredSubscriptionSnapshot, rawUrl: String, once: Boolean = false,
        allowed: () -> Boolean = { true }): Pair<SubscriptionFetchResult, PreparedSubscription> {
        val options = if (sameSubscriptionAuthority(snapshot.source, rawUrl)) snapshot.record.options
            else SubscriptionOptions.DEFAULT
        return download.run(options, once, {
            allowed() && store.readForUpdate(snapshot.record.id).revision == snapshot.revision
        }) { transport ->
            val fetched = transport.fetch(rawUrl, userAgent = options.userAgent)
            val reader = if (transport === safeFetcher) preparation else preparationFor(transport)
            fetched to reader.prepare(fetched.body, fetched.finalUri.toString())
        }
    }

    private suspend fun downloadReview(snapshot: StoredSubscriptionSnapshot, name: String, rawUrl: String,
        generation: Long, once: Boolean = false): SubscriptionUpdatePreview {
        val (fetched, prepared) = downloadUpdate(snapshot, rawUrl, once)
        return prepareReview(snapshot, name, remoteSource(rawUrl),
            fetched.body, fetched.finalUri.toString(), generation, fetched.remoteMetadata, downloaded = prepared)
    }

    suspend fun previewFile(id: String, name: String, uri: Uri): SubscriptionUpdatePreview = withContext(Dispatchers.IO) {
        val generation = beginReview()
        val snapshot = store.readForUpdate(id)
        val body = readSelectedLocalFile(uri)
        prepareReview(snapshot, name, LOCAL_IMPORT_SOURCE, body, LOCAL_IMPORT_SOURCE, generation)
    }

    internal suspend fun previewCheckpoint(id: String, checkpointGeneration: String? = null): SubscriptionUpdatePreview = withContext(Dispatchers.IO) {
        val generation = beginReview()
        val checkpoint = store.readCheckpoint(id, checkpointGeneration)
        val snapshot = checkpoint.snapshot
        prepareReview(snapshot, snapshot.record.name, snapshot.source, checkpoint.payload, snapshot.source, generation,
            localCheckpoint = checkpoint)
    }

    private suspend fun prepareReview(snapshot: StoredSubscriptionSnapshot, name: String, source: String,
        payload: String, resolutionSource: String, generation: Long, remoteMetadata: SubscriptionRemoteMetadata? = null,
        localCheckpoint: SubscriptionSecretStore.CheckpointPreview? = null,
        downloaded: PreparedSubscription? = null): SubscriptionUpdatePreview {
        val previous = snapshot.record
        val id = previous.id
        val prepared = downloaded ?: if (localCheckpoint != null) preparation.prepareOffline(payload)
            else prepareRuntimePayload(payload, resolutionSource)
        require(prepared.second.nodeCount > 0) { "订阅中没有可用节点" }
        val restoredNodes = localCheckpoint?.let { restoreCheckpointNodeIds(it.historicalNodes, prepared.second.nodes) }
        val removed = if (restoredNodes != null) {
            val restoredIds = restoredNodes.mapTo(hashSetOf(), StoredNode::id)
            previous.nodes.filterNot { it.id in restoredIds }
        } else unmatchedOccurrences(
            previous.nodes.numberedAs(prepared.second.nodes), prepared.second.nodes,
            { it.name to it.protocol }, { it.name to it.protocol },
        )
        val added = if (restoredNodes != null) {
            val currentIds = previous.nodes.mapTo(hashSetOf(), StoredNode::id)
            restoredNodes.filterNot { it.id in currentIds }.map(StoredNode::name)
        } else unmatchedOccurrences(
            prepared.second.nodes, previous.nodes.numberedAs(prepared.second.nodes),
            { it.name to it.protocol }, { it.name to it.protocol },
        ).map(ParsedNode::name)
        val diff = SubscriptionDiffer.compare(previous.nodes, prepared.second.nodes)
        val audit = SubscriptionGuard.audit(previous, prepared.second, snapshot.source, source, diff, resolutionSource)
        check(store.readForUpdate(id).revision == snapshot.revision) { "订阅已变化，请重新预览" }
        val preview = SubscriptionUpdatePreview(java.util.UUID.randomUUID().toString(), id,
            previous.nodeCount, prepared.second.nodeCount,
            added, removed.map { it.name }, removed.mapTo(linkedSetOf()) { it.id }, audit)
        val pending = PendingUpdate(preview, snapshot.revision, name, source, prepared,
            diff, System.nanoTime() + REVIEW_LIFETIME_NANOS, remoteMetadata, localCheckpoint?.generation)
        synchronized(reviewGate) {
            if (generation != reviewGeneration) throw CancellationException("订阅预览已取消或替换")
            pendingUpdate = pending
        }
        return preview
    }

    private fun beginReview(): Long = synchronized(reviewGate) {
        pendingUpdate = null
        ++reviewGeneration
    }

    fun discardReview() { beginReview() }

    internal fun discardReview(token: String) {
        synchronized(reviewGate) {
            if (pendingUpdate?.preview?.token == token) beginReview()
        }
    }

    suspend fun applyReview(token: String, acceptCountChange: Boolean): SubscriptionUpdate = withContext(Dispatchers.IO) {
        val pending = pendingUpdate
        require(pending != null && pending.preview.token == token && pending.expiresAtNanos - System.nanoTime() > 0L) {
            "预览已失效，请重新获取"
        }
        require(pending.preview.audit.canApply(acceptCountChange)) {
            "请先核对异常节点数量变化"
        }
        val saved = if (pending.localCheckpoint != null) {
            store.applyCheckpoint(pending.preview.subscriptionId, pending.revision, pending.localCheckpoint,
                pending.name, pending.source, pending.prepared, currentCoroutineContext())
        } else store.saveReviewed(pending.preview.subscriptionId, pending.revision, pending.name,
            pending.source, pending.prepared.first, pending.prepared.second, pending.prepared.counts,
            pending.remoteMetadata ?: SubscriptionRemoteMetadata(null, null), currentCoroutineContext())
        synchronized(reviewGate) { if (pendingUpdate === pending) pendingUpdate = null }
        SubscriptionUpdate(toDomain(saved), pending.diff, pending.preview.audit)
    }

    internal suspend fun exactNodeReview(): ExactNodeReview.Report = withContext(Dispatchers.IO) {
        val review = ExactNodeReview()
        val sources = store.reviewSources()
        var truncated = sources.size > 24
        var remaining = 16L * 1024 * 1024
        var examined = 0
        for ((id, label) in sources.take(24)) {
            currentCoroutineContext().ensureActive()
            val body = store.reviewBody(id, remaining)
            if (body == null) { truncated = true; continue }
            remaining -= body.bytes
            val nodes = try { ClashYamlCodec.read(body.text)["proxies"] as? List<*> }
            catch (_: SubscriptionImportException) { null }
            if (nodes == null) { truncated = true; continue }
            val ids = ReviewNodeTags.orderedIdentities(body.nodes, nodes)
            for ((index, node) in nodes.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (examined == ExactNodeReview.MAX_NODES) { truncated = true; break }
                examined++
                if (node is Map<*, *>) {
                    val identity = ids?.get(index)?.let {
                        ExactNodeReview.TagIdentity(it.id, body.epoch, body.generation, body.labels[it.id], body.tagRevision)
                    }
                    review.add(id, label, node, identity)
                } else truncated = true
            }
            if (examined == ExactNodeReview.MAX_NODES) {
                if (id != sources.last().first) truncated = true
                break
            }
        }
        review.report(truncated)
    }

    internal suspend fun changeExactNodeTags(group: List<ExactNodeReview.Origin>, label: String?, undo: Boolean = false) =
        withContext(Dispatchers.IO) { store.changeReviewTags(group, label, undo) }

    fun loadMetadata(): List<Subscription> = store.listWithRemoteStatus(includeNodes = false)
        .map { (record, remote) -> toDomain(record, remote) }

    internal fun loadDueRemoteMetadata(now: Long, interval: Long): List<Subscription> =
        store.listWithRemoteStatus(includeNodes = false) { record ->
            isScheduledRefreshDue(now, record.updatedAtMillis, interval)
        }.mapNotNull { (record, remote) -> if (remote) toDomain(record, remote = true) else null }

    internal fun loadScheduledMetadata(now: Long, globalHours: Int): List<Subscription> =
        store.listWithRemoteStatus(includeNodes = false) { record ->
            record.dueForScheduledRefresh(now, globalHours)
        }.mapNotNull { (record, remote) -> if (remote) toDomain(record, remote = true) else null }

    /** One encrypted-index read for both UI lists; caller owns the IO dispatcher. */
    fun loadSnapshot(): Pair<List<Subscription>, List<ProxyNode>> {
        val records = store.listWithRemoteStatus(includeNodes = true)
        return records.map { (record, remote) -> toDomain(record, remote) } to
            projectStoredSubscriptionNodes(records.map { it.first })
    }

    fun loadNodes(): List<ProxyNode> = projectStoredSubscriptionNodes(store.list())

    fun loadNodes(subscriptionId: String): List<ProxyNode> =
        store.get(subscriptionId)?.let { projectStoredSubscriptionNodes(listOf(it)) }.orEmpty()

    /** Returns only IDs whose encrypted source is an HTTPS URL; the URL never leaves this layer. */
    fun loadRemoteIds(): Set<String> = store.listWithRemoteStatus(includeNodes = false)
        .mapNotNullTo(linkedSetOf()) { (record, remote) -> record.id.takeIf { remote } }

    suspend fun loadEditor(subscriptionId: String): EditableSubscription =
        withContext(Dispatchers.IO) {
            val (record, source, counts) = store.readEditor(subscriptionId)
                ?: throw SubscriptionImportException("订阅不存在")
            val kind = subscriptionOrigin(source)
            EditableSubscription(
                id = record.id,
                name = record.name,
                sourceKind = kind,
                sourceUrl = source.takeIf {
                    kind == SubscriptionSourceKind.REMOTE
                }.orEmpty(),
                importCounts = counts,
            )
        }

    internal suspend fun manualBatchRows() = withContext(Dispatchers.IO) { store.manualBatchRows() }
    internal suspend fun editManualBatch(rows: List<ManualBatchRow>, prefix: String?, setTag: Boolean, tag: String?) =
        withContext(Dispatchers.IO) { store.editManualBatch(rows, prefix, setTag, tag, currentCoroutineContext()) }

    internal class ManualEditor(val node: ManualNodeDraft, val version: String, val epoch: String)

    internal suspend fun loadManualSocks(id: String): ManualEditor = withContext(Dispatchers.IO) {
        val (epoch, current) = ProfileStorage.access(appContext) {
            ProfileStorage.restoreEpoch(appContext) to store.manualNodeSnapshot(id)
        }
        val node = checkNotNull(ManualNodeDraft.read(ManualSocksNode.singleEntry(ClashYamlCodec.read(current.first))))
        ManualEditor(node, current.second.revision, epoch)
    }

    internal fun nodeFields(node: ProxyNode, expected: SubscriptionSecretStore.OptionsEditor) =
        store.nodeFields(node, expected)

    internal suspend fun copyNode(id: String, nodeId: String): ManualEditor = withContext(Dispatchers.IO) {
        ProfileStorage.access(appContext) {
            val (draft, revision) = store.copyNode(id, nodeId)
            ManualEditor(draft, revision, ProfileStorage.restoreEpoch(appContext))
        }
    }

    internal suspend fun createManualSocks(draft: ManualNodeDraft, copyOf: String? = null, original: ManualEditor? = null): Subscription =
        withContext(Dispatchers.IO) {
            val payload = ClashYamlCodec.write(mapOf("proxies" to listOf(draft.materialize())))
            val prepared = preparation.prepareOffline(payload)
            val job = currentCoroutineContext()
            ProfileStorage.access(appContext) {
                if (copyOf != null) {
                    check(original != null && original.epoch == ProfileStorage.restoreEpoch(appContext) &&
                        original.version == store.readForUpdate(copyOf).revision)
                }
                toDomain(store.save(draft.name, draft.protocol.source, prepared.first, prepared.second,
                    counts = prepared.counts, coroutine = job), remote = false)
            }
        }

    internal suspend fun editManualSocks(id: String, expected: ManualEditor, draft: ManualNodeDraft): Subscription =
        withContext(Dispatchers.IO) {
            val (body, current) = store.manualNodeSnapshot(id)
            check(current.revision == expected.version && draft.protocol == expected.node.protocol)
            val compiled = draft.materialize(ManualSocksNode.singleEntry(ClashYamlCodec.read(body)))
            val payload = ClashYamlCodec.write(mapOf("proxies" to listOf(compiled)))
            val prepared = preparation.prepareOffline(payload)
            val job = currentCoroutineContext()
            val saved = ProfileStorage.withCurrentEpoch(appContext, expected.epoch) {
                store.saveReviewed(id, expected.version, current.record.name, draft.protocol.source,
                    prepared.first, prepared.second, prepared.counts, coroutine = job)
            }
            toDomain(saved, remote = false)
        }

    suspend fun rename(subscriptionId: String, name: String, expectedEpoch: String? = null): Subscription =
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            val saved = if (expectedEpoch == null) {
                store.rename(subscriptionId, name, job)
            } else {
                ProfileStorage.withCurrentEpoch(appContext, expectedEpoch) { store.rename(subscriptionId, name, job) }
            }
            toDomain(saved)
        }

    /** Caller owns the IO dispatcher and, when updating routes/groups, the profile transaction. */
    internal fun deleteLocal(subscriptionId: String) = store.delete(subscriptionId)
    internal fun captureDeleted(id: String) = store.captureDeleted(id)
    internal fun restoreDeleted(value: SubscriptionSecretStore.Deleted) = store.restoreDeleted(value)
    internal fun saveOrder(ids: List<String>, expected: List<String>? = null) = store.saveOrder(ids, expected)
    internal fun optionsEditor(id: String) = store.optionsEditor(id)
    internal fun saveOptions(id: String, initial: SubscriptionSecretStore.OptionsEditor, next: SubscriptionOptions) =
        store.saveOptions(id, initial, next)

    suspend fun exportForLanTransfer(selectedIds: Set<String>): List<TransferSubscription> =
        withContext(Dispatchers.IO) { store.exportForTransfer(selectedIds) }

    suspend fun importFromLanTransfer(items: List<TransferSubscription>): List<Subscription> = withContext(Dispatchers.IO) {
        commitTransfer(prepareTransfer(items), currentCoroutineContext())
    }

    internal suspend fun prepareSubscriptionFile(items: List<TransferSubscription>): PreparedTransfer {
        val snapshot = store.captureTransfer(items, selectedFile = true)
        if (snapshot.previous.any { it != null }) throw ExistingFileSubscription()
        val entries = items.map { item ->
            val prepared = preparation.prepareOffline(item.payload)
            require(prepared.second.nodeCount > 0)
            NewSubscriptionBatchEntry(item.name, item.source, prepared.first, prepared.second, prepared.counts)
        }
        return PreparedTransfer(snapshot, entries)
    }

    /** Caller holds the profile lock for the selected epoch. */
    internal fun exportFileSelection(ids: Set<String>) = store.exportForTransfer(ids)

    internal fun backupRows() = store.backupRows()

    internal suspend fun prepareTransfer(
        items: List<TransferSubscription>,
        preserveIds: Boolean = false,
        offline: Boolean = false,
    ): PreparedTransfer {
        val snapshot = store.captureTransfer(items, preserveIds)
        val validated = items.mapIndexed { i, item ->
            val prepared = if (offline) {
                preparation.prepareOffline(item.payload)
            } else {
                prepareRuntimePayload(item.payload, item.source)
            }
            if (prepared.second.nodeCount == 0) throw SubscriptionImportException("订阅中没有可用节点")
            if (!offline) {
                snapshot.previous[i]?.let { existing ->
                    val audit = SubscriptionGuard.audit(existing.record, prepared.second, existing.source, item.source)
                    if (audit.blocked) throw SubscriptionGuardException(audit)
                }
            }
            NewSubscriptionBatchEntry(item.name, item.source, prepared.first, prepared.second, prepared.counts)
        }
        return PreparedTransfer(snapshot, validated)
    }

    internal fun commitTransfer(prepared: PreparedTransfer, coroutine: CoroutineContext,
        backup: List<SubscriptionBackupSettings>? = null): List<Subscription> =
        store.saveTransferredBatch(prepared.snapshot, prepared.entries, coroutine, backup).map { toDomain(it) }

    suspend fun replaceRemote(
        subscriptionId: String,
        name: String,
        rawUrl: String,
    ): SubscriptionUpdate = withContext(Dispatchers.IO) {
        downloadReplacement(store.readForUpdate(subscriptionId), name, rawUrl)
    }

    private suspend fun downloadReplacement(snapshot: StoredSubscriptionSnapshot, name: String, rawUrl: String): SubscriptionUpdate {
        val (fetched, prepared) = downloadUpdate(snapshot, rawUrl)
        return replacePayloadWithDiff(
            downloaded = prepared,
            snapshot = snapshot,
            name = name,
            source = remoteSource(rawUrl),
            payload = fetched.body,
            resolutionSource = fetched.finalUri.toString(),
            remoteMetadata = fetched.remoteMetadata,
        )
    }

    /**
     * Unattended refresh used by the scheduled job. A clean audit is applied directly; anything
     * the guard would block, or that removes a node an app/default route pins, is left for the
     * user to review so a background update can never silently change or break routing.
     */
    suspend fun autoRefreshRemote(subscriptionId: String, pinnedNodeIds: Set<String>): AutoRefreshOutcome =
        autoRefreshRemote(subscriptionId) { pinnedNodeIds }

    internal suspend fun autoRefreshRemote(
        subscriptionId: String,
        pinnedNodeIds: () -> Set<String>,
    ): AutoRefreshOutcome = withContext(Dispatchers.IO) {
        checkNotNull(applyAutomaticRefresh(store.readForUpdate(subscriptionId), pinnedNodeIds) { true })
    }

    internal suspend fun refreshAuthorized(id: String, authorized: () -> Boolean, pins: () -> Set<String>): AutoRefreshOutcome? {
        if (!authorized()) return null
        return applyAutomaticRefresh(store.readForUpdate(id), pins, authorized)
    }

    /** The JobScheduler queue is a snapshot. Recheck user choices at dispatch and at commit. */
    internal suspend fun refreshIfStillScheduled(subscriptionId: String, hoursAllowedNow: () -> Int,
        now: () -> Long = System::currentTimeMillis, pinnedNodeIds: () -> Set<String>): AutoRefreshOutcome? =
        withContext(Dispatchers.IO) {
            fun due(): Boolean = hoursAllowedNow().let { it > 0 && store.dueForScheduledRefresh(subscriptionId, now(), it) }
            val snapshot = ProfileStorage.access(appContext) {
                if (due()) store.readForUpdate(subscriptionId) else null
            } ?: return@withContext null
            // A queued remote source can be replaced by a local import before its turn.
            if (!snapshot.source.startsWith("https://", ignoreCase = true)) return@withContext null
            applyAutomaticRefresh(snapshot, pinnedNodeIds, ::due)
        }

    private suspend fun applyAutomaticRefresh(snapshot: StoredSubscriptionSnapshot, pinnedNodeIds: () -> Set<String>,
        stillScheduled: () -> Boolean): AutoRefreshOutcome? {
        val record = snapshot.record
        val subscriptionId = record.id
        val source = snapshot.source
        require(source.startsWith("https://", ignoreCase = true)) { "不是远程 HTTPS 订阅" }
        val (fetched, prepared) = downloadUpdate(snapshot, source, allowed = stillScheduled)
        val (runtimePayload, parsed) = prepared
        if (parsed.nodeCount == 0) throw SubscriptionImportException("订阅中没有可用节点")
        val diff = SubscriptionDiffer.compare(record.nodes, parsed.nodes)
        val audit = SubscriptionGuard.audit(record, parsed, source, source, diff, fetched.finalUri.toString())
        val coroutine = currentCoroutineContext()
        val removed = if (audit.blocked) emptyList() else removedByRefresh(record.nodes, parsed.nodes)
        return ProfileStorage.access(appContext) {
            coroutine.ensureActive()
            if (!stillScheduled()) return@access null
            // When an actual removal is possible, observe pins under the commit lock, never at download time.
            val pins = if (removed.isEmpty()) emptySet() else pinnedNodeIds()
            if (audit.blocked || removed.any { it.id in pins }) {
                store.recordRemoteMetadata(subscriptionId, fetched.usage, fetched.updateIntervalHours,
                    snapshot.revision, coroutine)
                AutoRefreshOutcome.NeedsReview(record.name)
            } else {
                val changed = store.saveAutomaticRefresh(snapshot, runtimePayload, parsed, prepared.counts, fetched.remoteMetadata, coroutine)
                AutoRefreshOutcome.Updated(record.name, diff, changed)
            }
        }
    }

    internal suspend fun refreshQuota(subscriptionId: String, expectedEpoch: String): Subscription = withContext(Dispatchers.IO) {
        val snapshot = store.quotaSnapshot(subscriptionId)
        if (snapshot.epoch != expectedEpoch) throw StaleProfileEditor()
        val previousExpiry = SubscriptionUsage.decode(snapshot.usage)?.expireEpochSeconds
        val response = download.run(snapshot.options, false, {
            val current = store.quotaSnapshot(subscriptionId)
            current.epoch == snapshot.epoch && current.version == snapshot.version && current.optionsRevision == snapshot.optionsRevision
        }) { it.fetch(snapshot.source, headersOnly = true, previousExpiry = previousExpiry, userAgent = snapshot.options.userAgent) }
        val usage = requireNotNull(response.usage)
        store.saveQuota(snapshot, usage, currentCoroutineContext())
        loadMetadata().single { it.id == subscriptionId }
    }

    /** Refreshes an existing HTTPS subscription without exposing its decrypted URL to UI state. */
    suspend fun refreshRemote(subscriptionId: String, expectedEpoch: String? = null): SubscriptionUpdate = withContext(Dispatchers.IO) {
        val snapshot = if (expectedEpoch == null) {
            store.readForUpdate(subscriptionId)
        } else {
            ProfileStorage.withCurrentEpoch(appContext, expectedEpoch) { store.readForUpdate(subscriptionId) }
        }
        val record = snapshot.record
        val source = snapshot.source
        require(source.startsWith("https://", ignoreCase = true)) {
            "「${record.name.subscriptionNameOr(UNNAMED_SUBSCRIPTION)}」不是远程 HTTPS 订阅，已跳过自动刷新"
        }
        downloadReplacement(snapshot, record.name, source)
    }

    /** Single-source refresh uses the same review transaction as the subscription detail editor.
     * Its encrypted URL stays in this layer; confirming consumes the exact fetched candidate. */
    suspend fun previewRemoteRefresh(subscriptionId: String, onceViaProxy: Boolean = false): SubscriptionUpdatePreview = withContext(Dispatchers.IO) {
        val generation = beginReview()
        val snapshot = store.readForUpdate(subscriptionId)
        downloadReview(snapshot, snapshot.record.name, snapshot.source, generation, onceViaProxy)
    }

    suspend fun replaceFile(
        subscriptionId: String,
        name: String,
        uri: Uri,
    ): SubscriptionUpdate = withContext(Dispatchers.IO) {
        val snapshot = store.readForUpdate(subscriptionId)
        val payload = readSelectedLocalFile(uri)
        replacePayloadWithDiff(snapshot, name, LOCAL_IMPORT_SOURCE, payload,
            remoteMetadata = SubscriptionRemoteMetadata(null, null))
    }

    internal suspend fun importRemoteOnce(epoch: String, name: String, rawUrl: String): Subscription =
        withContext(Dispatchers.IO) {
            val source = remoteSource(rawUrl)
            val fetched = safeFetcher.fetch(rawUrl)
            val prepared = prepareRuntimePayload(fetched.body, fetched.finalUri.toString())
            val (payload, parsed) = prepared
            require(parsed.nodeCount > 0)
            toDomain(store.saveNewRemote(epoch, name, source,
                payload, parsed, prepared.counts, fetched.remoteMetadata, currentCoroutineContext()))
        }

    /** The address to keep: checked, escaped and without the label that some panels append. */
    private fun remoteSource(rawUrl: String): String =
        SubscriptionRequestCompatibility.adapt(SubscriptionUrlPolicy().validate(rawUrl)).toString()

    suspend fun import(name: String, rawUrl: String): Subscription = withContext(Dispatchers.IO) {
        val fetched = safeFetcher.fetch(rawUrl)
        replacePayload(null, name, remoteSource(rawUrl), fetched.body,
            resolutionSource = fetched.finalUri.toString(), remoteMetadata = fetched.remoteMetadata)
    }

    /** Accepts either a remote HTTPS subscription or pasted URI/Base64/JSON content. */
    internal suspend fun importText(name: String, input: String, account: OpenVpnAccount? = null): Subscription = withContext(Dispatchers.IO) {
        val value = input.trim()
        if (utf8SizeUpTo(value, MAX_INLINE_BYTES) == null) {
            throw SubscriptionImportException("粘贴内容超过 ${MAX_INLINE_BYTES / (1024 * 1024)} MiB 限制")
        }
        if (qrDecoder.isRemoteLink(value)) {
            // Pasted client wrapper links must follow the same decoding/HTTPS policy as QR.
            importQr(name, value)
        } else {
            importPayload(name, INLINE_IMPORT_SOURCE, OpenVpnReader.withAccount(value, account))
        }
    }

    internal suspend fun importFile(name: String, uri: Uri, account: OpenVpnAccount? = null): Subscription = withContext(Dispatchers.IO) {
        val payload = readSelectedLocalFile(uri)
        importPayload(
            importedSubscriptionName(name, displayName(uri)),
            LOCAL_IMPORT_SOURCE,
            OpenVpnReader.withAccount(payload, account),
        )
    }

    suspend fun importQr(name: String, rawValue: String): Subscription =
        withContext(Dispatchers.IO) {
            when (val input = qrDecoder.decode(rawValue)) {
                is QrSubscriptionInput.RemoteUrl -> import(name, input.url)
                is QrSubscriptionInput.InlinePayload -> importPayload(
                    name,
                    QR_IMPORT_SOURCE,
                    input.payload,
                )
            }
        }

    private suspend fun importPayload(name: String, source: String, payload: String): Subscription =
        replacePayload(null, name, source, payload)

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private suspend fun replacePayload(
        subscriptionId: String?,
        name: String,
        source: String,
        payload: String,
        resolutionSource: String = source,
        remoteMetadata: SubscriptionRemoteMetadata? = null,
    ): Subscription {
        val prepared = prepareRuntimePayload(payload, resolutionSource)
        val (runtimePayload, parsed) = prepared
        if (parsed.nodeCount == 0) {
            throw SubscriptionImportException("订阅中没有可用节点")
        }
        return toDomain(
            store.save(
                name = name,
                url = source,
                payload = runtimePayload,
                parsed = parsed,
                id = subscriptionId ?: java.util.UUID.randomUUID().toString(),
                counts = prepared.counts,
                remoteMetadata = remoteMetadata,
                coroutine = currentCoroutineContext(),
            ),
            skipped = prepared.skipped,
        )
    }

    private suspend fun replacePayloadWithDiff(
        snapshot: StoredSubscriptionSnapshot,
        name: String,
        source: String,
        payload: String,
        resolutionSource: String = source,
        remoteMetadata: SubscriptionRemoteMetadata? = null,
        downloaded: PreparedSubscription? = null,
    ): SubscriptionUpdate {
        val previous = snapshot.record
        val prepared = downloaded ?: prepareRuntimePayload(payload, resolutionSource)
        val (runtimePayload, parsed) = prepared
        if (parsed.nodeCount == 0) {
            throw SubscriptionImportException("订阅中没有可用节点")
        }
        val diff = SubscriptionDiffer.compare(previous.nodes, parsed.nodes)
        if (diff.added != 0 || diff.removed != 0) throw SubscriptionReviewRequiredException()
        val audit = SubscriptionGuard.audit(
            previous = previous,
            candidate = parsed,
            oldSource = snapshot.source,
            newSource = source,
            diff = diff,
            responseSource = resolutionSource,
        )
        if (audit.blocked) {
            // The old encrypted metadata and payload are deliberately untouched. Callers can
            // display the finding and retry after inspecting the source.
            throw SubscriptionGuardException(audit)
        }
        currentCoroutineContext().ensureActive()
        val updated = store.saveReviewed(
            id = previous.id,
            expectedRevision = snapshot.revision,
            name = name,
            source = source,
            payload = runtimePayload,
            parsed = parsed,
            counts = prepared.counts,
            remoteMetadata = remoteMetadata,
            coroutine = currentCoroutineContext(),
        )
        return SubscriptionUpdate(toDomain(updated), diff, audit)
    }

    private suspend fun prepareRuntimePayload(payload: String, source: String = ""): PreparedSubscription =
        preparation.prepare(payload, source)

    private fun toDomain(
        record: StoredSubscription,
        remote: Boolean = runCatching { store.readUrl(record.id) }.getOrNull()
            ?.startsWith("https://", ignoreCase = true) == true,
        skipped: List<SkippedNode> = emptyList(),
    ) = Subscription(
        id = record.id,
        position = record.position,
        hiddenCount = record.nodes.count(record.options::hides),
        hasRuntimePayload = record.hasPayload,
        manualNode = record.manualNode,
        name = record.name,
        nodeCount = record.nodeCount,
        quota = record.usage?.let { usage ->
            SubscriptionQuota(
                usedBytes = usage.usedBytes,
                totalBytes = usage.totalBytes,
                expireAtMillis = usage.expireAtMillis,
                incompleteCounters = usage.incompleteCounters,
            )
        },
        updatedAtMillis = record.updatedAtMillis,
        remote = remote,
        skippedAtImport = SkippedNodeNotice.of(skipped.size, skipped.mapNotNull(SkippedNode::name)),
    )

    private companion object {
        const val REVIEW_LIFETIME_NANOS = 300_000_000_000L
        const val MAX_INLINE_BYTES = 5 * 1024 * 1024
    }
}

sealed interface AutoRefreshOutcome {
    val name: String
    data class Updated(override val name: String, val diff: SubscriptionDiff, val runtimeChanged: Boolean) : AutoRefreshOutcome
    data class NeedsReview(override val name: String) : AutoRefreshOutcome
}

data class SubscriptionUpdate(
    val subscription: Subscription,
    val diff: SubscriptionDiff,
    val audit: SubscriptionAudit = SubscriptionAudit.clean(),
)
