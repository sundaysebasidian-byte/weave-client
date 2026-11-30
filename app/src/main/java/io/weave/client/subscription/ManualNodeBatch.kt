package io.weave.client.subscription

/** Presentation-only snapshot. No credentials or network addresses are passed to the batch dialog. */
internal class ManualBatchRow(
    val sourceId: String, val nodeId: String, val name: String, val label: String?,
    val generation: String, val epoch: String, val labelRevision: Long,
)

internal object ManualNodeBatch {
    const val LIMIT = 64

    /** One deterministic preview is used both on screen and at commit. No implicit tag removal. */
    fun names(rows: List<ManualBatchRow>, prefix: String?): Map<String, String> {
        require(rows.size in 1..LIMIT && rows.distinctBy { it.sourceId }.size == rows.size)
        if (prefix == null) return rows.associate { it.sourceId to it.name }
        val clean = requireNotNull(ReviewNodeTags.normalize(prefix))
        val width = rows.size.toString().length.coerceAtLeast(2)
        return rows.mapIndexed { i, row -> row.sourceId to "$clean ${(i + 1).toString().padStart(width, '0')}" }.toMap()
    }
}
