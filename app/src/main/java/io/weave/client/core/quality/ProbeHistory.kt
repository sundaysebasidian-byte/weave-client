package io.weave.client.core.quality

import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.domain.ProxyNode
import io.weave.client.lowerHex
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** App-process only. Contains only local dates, hashed IDs and observations from accepted manual checks. */
internal class ProbeHistory(private val dir: File) {
    data class Consent(val token: String, val days: Int)
    data class Daily(val day: Long, val runs: Int, val successes: Int, val attempts: Int, val median: Int?)
    private data class Run(val time: Long, val key: String, val attempts: Int, val successes: Int, val median: Int?)
    private val settings = File(dir, "consent")

    @Synchronized fun consent(): Consent? {
        if (!settings.isFile) return null
        val fields = settings.readText().split(' ')
        val days = fields.getOrNull(1)?.toIntOrNull()
        return if (fields.size == 2 && (days == 1 || days == 7)) Consent(fields[0], days) else null
    }

    @Synchronized fun configure(days: Int, today: Long) {
        require(days == 0 || days == 1 || days == 7)
        val old = consent()
        if (days == 0 || old == null) {
            // Revoke first, including when cleanup fails. A new opt-in never adopts old files.
            Files.deleteIfExists(settings.toPath())
            dailyFiles().forEach { Files.deleteIfExists(it.first.toPath()) }
            Files.deleteIfExists(File(dir, "pending").toPath())
        } else prune(today, minOf(days, old.days))
        if (days != 0) write(settings, "${UUID.randomUUID()} $days")
    }

    @Synchronized fun clear(today: Long) {
        val days = consent()?.days ?: return
        configure(0, today)
        configure(days, today)
    }

    @Synchronized fun record(
        token: String, measuredDay: Long, today: Long, time: Long, subscriptionId: String,
        measurements: List<NodeHealthSnapshot>, catalog: List<ProxyNode>,
    ) {
        val cfg = consent()?.takeIf { it.token == token } ?: return
        prune(today, cfg.days)
        if (measuredDay !in (today - cfg.days + 1)..today || time < 0 || measurements.isEmpty()) return
        val keys = HashMap<String, String?>()
        for (node in catalog) if (node.subscriptionId == subscriptionId) {
            keys[node.name] = if (node.name in keys && keys[node.name] != node.id) null else node.id
        }
        val entries = measurements.mapNotNull { row ->
            val id = keys[row.name] ?: return@mapNotNull null
            Run(time, key(subscriptionId, id), row.samples, row.successfulSamples, row.latencyMs).takeIf(::valid)
        }
        if (entries.isEmpty()) return
        val file = File(dir, "day-$measuredDay")
        val rows = (read(file) + entries).asReversed().distinctBy { it.time to it.key }.take(MAX_ROWS).asReversed()
        write(file, rows.joinToString("\n") { "${it.time} ${it.key} ${it.attempts} ${it.successes} ${it.median ?: "-"}" })
    }

    @Synchronized fun daily(today: Long, now: Long, subscriptionId: String, nodeId: String): List<Daily>? {
        val cfg = consent() ?: return null
        prune(today, cfg.days)
        val key = key(subscriptionId, nodeId)
        return (today downTo today - cfg.days + 1).mapNotNull { day ->
            val rows = read(File(dir, "day-$day"), key).filter { it.time <= now }
            if (rows.isEmpty()) return@mapNotNull null
            val delays = rows.mapNotNull { it.median }.sorted()
            val middle = delays.size / 2
            val median = if (delays.isEmpty()) null else (delays[(delays.size - 1) / 2] + delays[middle]) / 2
            Daily(day, rows.size, rows.sumOf { it.successes }, rows.sumOf { it.attempts }, median)
        }
    }

    private fun key(subscription: String, node: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("${subscription.length}:$subscription$node".toByteArray(Charsets.UTF_8)).lowerHex(16)

    private fun valid(row: Run) = row.time >= 0 && keyPattern.matches(row.key) && row.attempts in 1..100 &&
        row.successes in 0..row.attempts && (row.median == null) == (row.successes == 0) &&
        (row.median == null || row.median in 1..10_000)

    private fun read(file: File, key: String? = null): List<Run> {
        if (!file.isFile) return emptyList()
        return file.useLines { lines ->
            lines.take(MAX_ROWS).mapNotNull { line ->
                if (key != null) {
                    val start = line.indexOf(' ') + 1
                    if (start == 0 || line.getOrNull(start + key.length) != ' ' ||
                        !line.regionMatches(start, key, 0, key.length)) return@mapNotNull null
                }
                val fields = line.split(' ', limit = 6)
                if (fields.size != 5) return@mapNotNull null
                val time = fields[0].toLongOrNull() ?: return@mapNotNull null
                val attempts = fields[2].toIntOrNull() ?: return@mapNotNull null
                val successes = fields[3].toIntOrNull() ?: return@mapNotNull null
                val median = if (fields[4] == "-") null else fields[4].toIntOrNull() ?: return@mapNotNull null
                Run(time, fields[1], attempts, successes, median).takeIf(::valid)
            }.toList()
        }
    }

    private fun dailyFiles(): List<Pair<File, Long>> =
        (dir.listFiles() ?: if (Files.notExists(dir.toPath())) emptyArray() else throw IOException("Cannot list probe history"))
            .mapNotNull { file -> file.name.takeIf { it.startsWith("day-") }?.substring(4)?.toLongOrNull()?.let { file to it } }

    private fun prune(today: Long, days: Int) {
        for ((file, day) in dailyFiles()) if (day !in (today - days + 1)..today) Files.deleteIfExists(file.toPath())
    }

    private fun write(file: File, data: String) {
        Files.createDirectories(dir.toPath())
        val pending = File(dir, "pending")
        pending.writeText(data)
        Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private companion object {
        private const val MAX_ROWS = 8_192
        private val keyPattern = Regex("[0-9a-f]{32}")
    }
}
