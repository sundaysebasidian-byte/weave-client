package io.weave.client.subscription

/** Safe metadata only. Subscription credentials and payload never enter UI state. */
data class MigrationPreview(
    val token: String,
    val name: String,
    val format: SubscriptionFormat,
    val protocols: Set<String>,
    val counts: SubscriptionImportCounts,
    val remote: Boolean,
)

internal class PendingMigration(
    val preview: MigrationPreview,
    val source: String,
    val prepared: PreparedSubscription,
    val remoteMetadata: SubscriptionRemoteMetadata?,
    val expiresAtNanos: Long,
)

/** One explicit preview per import, expiring after five minutes and consumed exactly once. */
internal class MigrationPreviewSession(private val clock: () -> Long = System::nanoTime) {
    private var pending: PendingMigration? = null

    @Synchronized fun prepare(
        name: String, source: String, prepared: PreparedSubscription,
        remoteMetadata: SubscriptionRemoteMetadata? = null,
    ): MigrationPreview {
        pending = null
        require(prepared.second.nodeCount > 0) { "订阅中没有可用节点" }
        val preview = MigrationPreview(
            java.util.UUID.randomUUID().toString(), name, prepared.inputFormat,
            prepared.second.protocols, prepared.counts, source.startsWith("https://", true),
        )
        pending = PendingMigration(preview, source, prepared, remoteMetadata, clock() + 300_000_000_000L)
        return preview
    }

    @Synchronized fun consume(token: String): PendingMigration {
        if (pending?.let { it.expiresAtNanos - clock() <= 0L } == true) clear()
        val value = pending
        require(value != null && value.preview.token == token) {
            "预览已失效，请重新获取"
        }
        pending = null
        return value
    }

    @Synchronized fun clear() { pending = null }
}

/** A slow file, fetch, or provider parse cannot replace a later preview or resurrect a dismissed one. */
internal class MigrationRequestGate {
    private var revision = 0L

    @Synchronized fun <T> begin(reset: () -> T): Pair<Long, T> {
        val value = reset() // A stale selection token must not invalidate the current request.
        return ++revision to value
    }

    @Synchronized fun checkCurrent(ticket: Long) {
        if (ticket != revision) throw java.util.concurrent.CancellationException("订阅预览已取消或替换")
    }

    @Synchronized fun <T> publish(ticket: Long, publish: () -> T): T {
        checkCurrent(ticket)
        return publish()
    }

    /** A successful old save must not dismiss a newer catalogue while its write was in flight. */
    @Synchronized fun ifCurrent(ticket: Long, action: () -> Unit) {
        if (revision == ticket) action()
    }
}
