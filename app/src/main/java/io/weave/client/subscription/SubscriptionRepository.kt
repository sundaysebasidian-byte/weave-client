package io.weave.client.subscription

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.weave.client.data.ProfileStorage
import io.weave.client.data.utf8SizeUpTo
import io.weave.client.domain.EditableSubscription
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionQuota
import io.weave.client.domain.SubscriptionSourceKind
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
    private val providerResolver = ClashProviderResolver(
        fetch = { safeFetcher.fetch(it, adaptMainSubscription = false) },
    )
    private val preparation = SubscriptionPreparation(providerResolver, parser)
    private val appContext = context.applicationContext
    private val contentResolver = appContext.contentResolver
    private data class PendingUpdate(val preview: SubscriptionUpdatePreview, val revision: String,
        val name: String, val source: String, val prepared: PreparedSubscription, val diff: SubscriptionDiff,
        val expiresAtNanos: Long, val fetched: SubscriptionFetchResult? = null)
    @Volatile private var pendingUpdate: PendingUpdate? = null
    private val reviewGate = Any()
    private var reviewGeneration = 0L
    private val migrationPreview = MigrationPreviewSession()
    private val clientSources = ClientSourceSession()
    private val migrationBatch = MigrationBatchSession()
    private val cmfaSource = CmfaDocumentsSource(contentResolver, localReader)

    suspend fun listCmfaSubscriptions(tree: Uri): ClientSourceCatalogue = withContext(Dispatchers.IO) {
        discardClientSources()
        try { clientSources.prepare("CMFA", cmfaSource.catalogue(tree)) }
        catch (error: SecurityException) { throw SubscriptionImportException("无法读取所选订阅文件") }
    }

    suspend fun listKaringSubscriptions(uri: Uri): ClientSourceCatalogue = withContext(Dispatchers.IO) {
        discardClientSources()
        try {
            val records = contentResolver.openInputStream(uri)?.use { KaringBackupSource().catalogue(it) }
                ?: throw SubscriptionImportException("无法读取所选订阅文件")
            clientSources.prepare("Karing", records)
        } catch (error: SecurityException) { throw SubscriptionImportException("无法读取所选订阅文件") }
    }

    suspend fun previewClientSourceSelection(token: String, selected: Set<String>): MigrationBatchPreview = withContext(Dispatchers.IO) {
        migrationBatch.clear()
        val records = clientSources.select(token, selected)
        var remaining = 20 * 1024 * 1024
        val prepared = records.map { record ->
            val payload = record.read()
            remaining -= utf8SizeUpTo(payload, remaining)
                ?: throw SubscriptionImportException("订阅内容超过大小限制")
            val normalized = prepareRuntimePayload(payload, record.source)
            require(record.expectedNodes == null || record.expectedNodes == normalized.counts.imported) { "订阅规范化前后节点不一致，已停止保存" }
            PreparedSourceMigration(record.entry.name, record.source, normalized)
        }
        migrationBatch.prepare(prepared)
    }

    suspend fun applyClientSourceSelection(token: String): List<Subscription> = withContext(Dispatchers.IO) {
        val records = migrationBatch.consume(token)
        val saved = store.saveNewBatch(records.map { NewSubscriptionBatchEntry(it.name, it.source,
            it.prepared.first, it.prepared.second, it.prepared.counts) }, currentCoroutineContext())
        clientSources.clear()
        saved.map { toDomain(it) }
    }

    fun discardClientSources() { clientSources.clear(); migrationBatch.clear(); migrationPreview.clear() }

    suspend fun previewMigrationFile(name: String, uri: Uri): MigrationPreview = withContext(Dispatchers.IO) {
        discardClientSources()
        val payload = contentResolver.openInputStream(uri)?.use(localReader::read)
            ?: throw SubscriptionImportException("无法读取所选订阅文件")
        migrationPreview.prepare(importedSubscriptionName(name, displayName(uri)), LOCAL_IMPORT_SOURCE,
            prepareRuntimePayload(payload, LOCAL_IMPORT_SOURCE))
    }

    suspend fun previewMigrationText(name: String, input: String): MigrationPreview = withContext(Dispatchers.IO) {
        discardClientSources()
        val value = input.trim()
        require(utf8SizeUpTo(value, MAX_INLINE_BYTES) != null) { "粘贴内容超过 5 MiB 限制" }
        if (qrDecoder.isRemoteLink(value)) {
            val link = qrDecoder.decode(value) as QrSubscriptionInput.RemoteUrl
            val fetched = safeFetcher.fetch(link.url)
            val source = SubscriptionRequestCompatibility.adapt(java.net.URI(link.url)).toString()
            migrationPreview.prepare(importedSubscriptionName(name, null), source,
                prepareRuntimePayload(fetched.body, fetched.finalUri.toString()), fetched)
        } else {
            migrationPreview.prepare(importedSubscriptionName(name, null), INLINE_IMPORT_SOURCE,
                prepareRuntimePayload(value, INLINE_IMPORT_SOURCE))
        }
    }

    fun discardMigrationPreview() = discardClientSources()

    suspend fun applyMigrationPreview(token: String): Subscription = withContext(Dispatchers.IO) {
        val pending = migrationPreview.consume(token)
        val saved = store.save(pending.preview.name, pending.source, pending.prepared.first,
            pending.prepared.second, counts = pending.prepared.counts, remoteMetadata = pending.fetched?.remoteMetadata)
        toDomain(saved)
    }

    suspend fun previewRemote(id: String, name: String, rawUrl: String): SubscriptionUpdatePreview = withContext(Dispatchers.IO) {
        val generation = beginReview()
        downloadReview(store.readForUpdate(id), name, rawUrl, generation)
    }

    private suspend fun downloadReview(snapshot: StoredSubscriptionSnapshot, name: String, rawUrl: String,
        generation: Long): SubscriptionUpdatePreview {
        val fetched = safeFetcher.fetch(rawUrl)
        return prepareReview(snapshot, name, SubscriptionRequestCompatibility.adapt(java.net.URI(rawUrl.trim())).toString(),
            fetched.body, fetched.finalUri.toString(), generation, fetched)
    }

    suspend fun previewFile(id: String, name: String, uri: Uri): SubscriptionUpdatePreview = withContext(Dispatchers.IO) {
        val generation = beginReview()
        val snapshot = store.readForUpdate(id)
        val body = contentResolver.openInputStream(uri)?.use(localReader::read)
            ?: throw SubscriptionImportException("无法读取所选订阅文件")
        prepareReview(snapshot, name, LOCAL_IMPORT_SOURCE, body, LOCAL_IMPORT_SOURCE, generation)
    }

    private suspend fun prepareReview(snapshot: StoredSubscriptionSnapshot, name: String, source: String,
        payload: String, resolutionSource: String, generation: Long, fetched: SubscriptionFetchResult? = null): SubscriptionUpdatePreview {
        val previous = snapshot.record
        val id = previous.id
        val prepared = prepareRuntimePayload(payload, resolutionSource)
        require(prepared.second.nodeCount > 0) { "订阅中没有可用节点" }
        val removed = unmatchedOccurrences(
            previous.nodes, prepared.second.nodes,
            { it.name to it.protocol }, { it.name to it.protocol },
        )
        val diff = SubscriptionDiffer.compare(previous.nodes, prepared.second.nodes)
        val audit = SubscriptionGuard.audit(previous, prepared.second, snapshot.source, source, diff, resolutionSource)
        check(store.readForUpdate(id).revision == snapshot.revision) { "订阅已变化，请重新预览" }
        val preview = SubscriptionUpdatePreview(java.util.UUID.randomUUID().toString(), id,
            previous.nodeCount, prepared.second.nodeCount,
            unmatchedOccurrences(
                prepared.second.nodes, previous.nodes,
                { it.name to it.protocol }, { it.name to it.protocol },
            ).map { it.name },
            removed.map { it.name }, removed.mapTo(linkedSetOf()) { it.id }, audit)
        val pending = PendingUpdate(preview, snapshot.revision, name, source, prepared,
            diff, System.nanoTime() + REVIEW_LIFETIME_NANOS, fetched)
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
        val saved = store.saveReviewed(pending.preview.subscriptionId, pending.revision, pending.name,
            pending.source, pending.prepared.first, pending.prepared.second, pending.prepared.counts,
            pending.fetched?.remoteMetadata ?: SubscriptionRemoteMetadata(null, null), currentCoroutineContext())
        synchronized(reviewGate) { if (pendingUpdate === pending) pendingUpdate = null }
        SubscriptionUpdate(toDomain(saved), pending.diff, pending.preview.audit)
    }

    fun loadMetadata(): List<Subscription> = store.listWithRemoteStatus(includeNodes = false)
        .map { (record, remote) -> toDomain(record, remote) }

    internal fun loadDueRemoteMetadata(now: Long, interval: Long): List<Subscription> =
        store.listWithRemoteStatus(includeNodes = false) { record ->
            isScheduledRefreshDue(now, record.updatedAtMillis, interval)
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
            val kind = when {
                source.startsWith("https://", ignoreCase = true) ->
                    SubscriptionSourceKind.REMOTE
                source == LOCAL_IMPORT_SOURCE ->
                    SubscriptionSourceKind.LOCAL_FILE
                else ->
                    SubscriptionSourceKind.QR_CODE
            }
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

    suspend fun rename(subscriptionId: String, name: String): Subscription =
        withContext(Dispatchers.IO) {
            toDomain(store.rename(subscriptionId, name, currentCoroutineContext()))
        }

    /** Caller owns the IO dispatcher and, when updating routes/groups, the profile transaction. */
    internal fun deleteLocal(subscriptionId: String) = store.delete(subscriptionId)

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

    internal fun exportAllForBackup(): List<TransferSubscription> =
        store.exportAllForBackup()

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

    internal fun commitTransfer(prepared: PreparedTransfer, coroutine: CoroutineContext): List<Subscription> =
        store.saveTransferredBatch(prepared.snapshot, prepared.entries, coroutine).map { toDomain(it) }

    suspend fun replaceRemote(
        subscriptionId: String,
        name: String,
        rawUrl: String,
    ): SubscriptionUpdate = withContext(Dispatchers.IO) {
        downloadReplacement(store.readForUpdate(subscriptionId), name, rawUrl)
    }

    private suspend fun downloadReplacement(snapshot: StoredSubscriptionSnapshot, name: String, rawUrl: String): SubscriptionUpdate {
        val fetched = safeFetcher.fetch(rawUrl)
        return replacePayloadWithDiff(
            snapshot = snapshot,
            name = name,
            source = SubscriptionRequestCompatibility.adapt(java.net.URI(rawUrl.trim())).toString(),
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
        val snapshot = store.readForUpdate(subscriptionId)
        val record = snapshot.record
        val source = snapshot.source
        require(source.startsWith("https://", ignoreCase = true)) { "不是远程 HTTPS 订阅" }
        val fetched = safeFetcher.fetch(source)
        val prepared = prepareRuntimePayload(fetched.body, fetched.finalUri.toString())
        val (runtimePayload, parsed) = prepared
        if (parsed.nodeCount == 0) throw SubscriptionImportException("订阅中没有可用节点")
        val diff = SubscriptionDiffer.compare(record.nodes, parsed.nodes)
        val audit = SubscriptionGuard.audit(record, parsed, source, source, diff, fetched.finalUri.toString())
        val coroutine = currentCoroutineContext()
        ProfileStorage.access(appContext) {
            coroutine.ensureActive()
            // A device can receive a new sharing grant while the provider is being fetched.
            val pins = if (audit.blocked) emptySet() else pinnedNodeIds()
            if (audit.blocked || pins.isNotEmpty() && unmatchedOccurrences(
                    record.nodes, parsed.nodes, { it.name to it.protocol }, { it.name to it.protocol },
                ).any { it.id in pins }
            ) {
                store.recordRemoteMetadata(subscriptionId, fetched.usage, fetched.updateIntervalHours,
                    snapshot.revision, coroutine)
                AutoRefreshOutcome.NeedsReview(record.name)
            } else {
                store.saveReviewed(subscriptionId, snapshot.revision, record.name, source, runtimePayload, parsed,
                    prepared.counts, fetched.remoteMetadata, coroutine)
                AutoRefreshOutcome.Updated(record.name, diff)
            }
        }
    }

    /** Refreshes an existing HTTPS subscription without exposing its decrypted URL to UI state. */
    suspend fun refreshRemote(subscriptionId: String): SubscriptionUpdate = withContext(Dispatchers.IO) {
        val snapshot = store.readForUpdate(subscriptionId)
        val record = snapshot.record
        val source = snapshot.source
        require(source.startsWith("https://", ignoreCase = true)) {
            "「${record.name}」不是远程 HTTPS 订阅，已跳过自动刷新"
        }
        downloadReplacement(snapshot, record.name, source)
    }

    /** Single-source refresh uses the same review transaction as the subscription detail editor.
     * Its encrypted URL stays in this layer; confirming consumes the exact fetched candidate. */
    suspend fun previewRemoteRefresh(subscriptionId: String): SubscriptionUpdatePreview = withContext(Dispatchers.IO) {
        val generation = beginReview()
        val snapshot = store.readForUpdate(subscriptionId)
        downloadReview(snapshot, snapshot.record.name, snapshot.source, generation)
    }

    suspend fun replaceFile(
        subscriptionId: String,
        name: String,
        uri: Uri,
    ): SubscriptionUpdate = withContext(Dispatchers.IO) {
        val snapshot = store.readForUpdate(subscriptionId)
        val payload = contentResolver.openInputStream(uri)?.use(localReader::read)
            ?: throw SubscriptionImportException("无法读取所选订阅文件")
        replacePayloadWithDiff(snapshot, name, LOCAL_IMPORT_SOURCE, payload,
            remoteMetadata = SubscriptionRemoteMetadata(null, null))
    }

    suspend fun import(name: String, rawUrl: String): Subscription = withContext(Dispatchers.IO) {
        val fetched = safeFetcher.fetch(rawUrl)
        replacePayload(null, name, SubscriptionRequestCompatibility.adapt(java.net.URI(rawUrl.trim())).toString(), fetched.body,
            resolutionSource = fetched.finalUri.toString(), remoteMetadata = fetched.remoteMetadata)
    }

    /** Accepts either a remote HTTPS subscription or pasted URI/Base64/JSON content. */
    suspend fun importText(name: String, input: String): Subscription = withContext(Dispatchers.IO) {
        val value = input.trim()
        if (utf8SizeUpTo(value, MAX_INLINE_BYTES) == null) {
            throw SubscriptionImportException("粘贴内容超过 ${MAX_INLINE_BYTES / (1024 * 1024)} MiB 限制")
        }
        if (qrDecoder.isRemoteLink(value)) {
            // Pasted client wrapper links must follow the same decoding/HTTPS policy as QR.
            importQr(name, value)
        } else {
            importPayload(name, INLINE_IMPORT_SOURCE, value)
        }
    }

    suspend fun importFile(name: String, uri: Uri): Subscription = withContext(Dispatchers.IO) {
        val payload = contentResolver.openInputStream(uri)?.use(localReader::read)
            ?: throw SubscriptionImportException("无法读取所选订阅文件")
        importPayload(
            importedSubscriptionName(name, displayName(uri)),
            LOCAL_IMPORT_SOURCE,
            payload,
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
        )
    }

    private suspend fun replacePayloadWithDiff(
        snapshot: StoredSubscriptionSnapshot,
        name: String,
        source: String,
        payload: String,
        resolutionSource: String = source,
        remoteMetadata: SubscriptionRemoteMetadata? = null,
    ): SubscriptionUpdate {
        val previous = snapshot.record
        val prepared = prepareRuntimePayload(payload, resolutionSource)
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
    ) = Subscription(
        id = record.id,
        hasRuntimePayload = record.hasPayload,
        name = record.name,
        nodeCount = record.nodeCount,
        quota = record.usage?.let { usage ->
            SubscriptionQuota(
                usedBytes = usage.usedBytes,
                totalBytes = usage.totalBytes,
                expireAtMillis = usage.expireAtMillis,
            )
        },
        updatedAtMillis = record.updatedAtMillis,
        remote = remote,
    )

    private companion object {
        const val LOCAL_IMPORT_SOURCE = "local://user-selected-file"
        const val QR_IMPORT_SOURCE = "qr://locally-scanned-payload"
        const val INLINE_IMPORT_SOURCE = "inline://pasted-payload"
        const val REVIEW_LIFETIME_NANOS = 300_000_000_000L
        const val MAX_INLINE_BYTES = 5 * 1024 * 1024
    }
}

sealed interface AutoRefreshOutcome {
    val name: String
    data class Updated(override val name: String, val diff: SubscriptionDiff) : AutoRefreshOutcome
    data class NeedsReview(override val name: String) : AutoRefreshOutcome
}

data class SubscriptionUpdate(
    val subscription: Subscription,
    val diff: SubscriptionDiff,
    val audit: SubscriptionAudit = SubscriptionAudit.clean(),
)
