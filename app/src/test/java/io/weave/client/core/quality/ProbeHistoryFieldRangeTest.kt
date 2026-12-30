package io.weave.client.core.quality
import io.weave.client.domain.ProxyNode
import java.io.File
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.lowerHex
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.junit.Test
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
class ProbeHistoryFieldRangeTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun signedUnicodeOverflowAndTransportStillMatchExactArchivedReference() {
  val dir=temp.root;val first=ProbeHistory(dir);val old=OldProbeHistory(dir);val day=22000L
  first.configure(1,day)
  val node=ProxyNode("id","n","","s","ss",null)
  first.record(first.consent()!!.token,day,day,1,"s",listOf(io.weave.client.core.engine.NodeHealthSnapshot("n","ss",42)),listOf(node))
  val f=File(dir,"day-$day");val key=f.readText().split(' ')[1]
  val values=listOf("0","1","+1","-0","-1","١","１２","01","2147483648","9223372036854775807","9223372036854775808","", "+","１２x","1​","-")
  val random=kotlin.random.Random(20709)
  val rows=List(6000){ val t=values.random(random);val a=values.random(random);val s=values.random(random);val delay=values.random(random);val tr=listOf(""," WIFI"," MOBILE"," ALL"," WIFIx"," wifi").random(random);"$t $key $a $s $delay$tr" }+
      listOf("9223372036854775807 $key +1 ١ １２ MOBILE","+1 $key 1 1 40 WIFI","0 $key 1 -0 -")
  f.writeText(rows.joinToString("\n"))
  for(t in ProbeTransport.entries)assertEquals(old.daily(day,Long.MAX_VALUE,"s",node.id,t).toString(),first.daily(day,Long.MAX_VALUE,"s",node.id,t).toString())
  assertEquals(old.report(day,Long.MAX_VALUE,1,listOf(node)),first.report(day,Long.MAX_VALUE,1,listOf(node)))
 }
}

// Frozen test-only pre-optimization implementation; exact class body from P09 parity fixture.
/** App-process only. Contains only local dates, hashed IDs and observations from accepted manual checks. */
internal class OldProbeHistory(private val dir: File) {
    data class Consent(val token: String, val days: Int)
    data class Daily(val day: Long, val runs: Int, val successes: Int, val attempts: Int, val median: Int?)
    private data class Run(
        val time: Long, val key: String, val attempts: Int, val successes: Int,
        val median: Int?, val transport: ProbeTransport,
    )
    private val settings = File(dir, "consent")

    @Synchronized fun consent(): Consent? {
        // The writer emits a canonical lower-case UUID, one space and the retained days.
        // A partial settings file must not grant access to old observations.
        if (!settings.isFile || settings.length() !in 38L..39L) return null
        val raw = settings.readText()
        if (raw.length !in 38..39 || raw[36] != ' ') return null
        val token = raw.substring(0, 36)
        if (runCatching { UUID.fromString(token) }.getOrNull()?.toString() != token) return null
        val days = when (raw.substring(37)) { "1" -> 1; "7" -> 7; "$MONTH" -> MONTH; else -> return null }
        return Consent(token, days)
    }

    @Synchronized fun configure(days: Int, today: Long) {
        require(days == 0 || days == 1 || days == 7 || days == MONTH)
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
        transport: ProbeTransport = ProbeTransport.ALL,
    ) {
        val cfg = consent()?.takeIf { it.token == token } ?: return
        prune(today, cfg.days)
        if (measuredDay !in (today - cfg.days + 1)..today || time < 0 || measurements.isEmpty()) return
        val keys = HashMap<String, String?>()
        for (node in catalog) if (node.subscriptionId == subscriptionId) {
            keys[node.name] = if (node.name in keys && keys[node.name] != node.id) null else node.id
        }
        val digest = MessageDigest.getInstance("SHA-256")
        // Newest first: stop decoding measurements once the distinct daily limit is reached.
        val entries = measurements.asReversed().asSequence().mapNotNull { row ->
            val id = keys[row.name] ?: return@mapNotNull null
            Run(time, key(subscriptionId, id, digest), row.samples, row.successfulSamples, row.latencyMs, transport)
                .takeIf { valid(it, knownKey = true) }
        }.iterator()
        if (!entries.hasNext()) return
        val file = File(dir, "day-$measuredDay")
        // A full batch of distinct new observations supersedes the old day entirely.
        val older = sequence {
            val prior = ArrayList<Run>()
            read(file) { prior.add(it) }
            yieldAll(prior.asReversed())
        }
        val rows = (entries.asSequence() + older)
            .distinctBy { it.time to it.key }.take(MAX_ROWS).toList().asReversed()
        // The typical timestamp, 32-character key and counters fit in ~64 chars per line.
        write(file, buildString(rows.size * 64) {
            for (row in rows) {
                if (isNotEmpty()) append('\n')
                append(row.time).append(' ').append(row.key).append(' ')
                append(row.attempts).append(' ').append(row.successes).append(' ')
                if (row.median == null) append('-') else append(row.median)
                if (row.transport != ProbeTransport.ALL) append(' ').append(row.transport.name)
            }
        })
    }

    @Synchronized fun daily(today: Long, now: Long, subscriptionId: String, nodeId: String,
        transport: ProbeTransport = ProbeTransport.ALL): List<Daily>? {
        val cfg = consent() ?: return null
        prune(today, cfg.days)
        val key = key(subscriptionId, nodeId)
        return (today downTo today - cfg.days + 1).mapNotNull { day ->
            var runs = 0
            var successes = 0
            var attempts = 0
            var delays = IntArray(0)
            var size = 0
            read(File(dir, "day-$day"), key) { row ->
                if (row.time <= now && (transport == ProbeTransport.ALL || row.transport == transport)) {
                    runs++
                    successes += row.successes
                    attempts += row.attempts
                    row.median?.let {
                        if (size == delays.size) delays = delays.copyOf(maxOf(8, size * 2))
                        delays[size++] = it
                    }
                }
            }
            if (runs == 0) return@mapNotNull null
            delays.sort(0, size)
            val median = if (size == 0) null else (delays[(size - 1) / 2] + delays[size / 2]) / 2
            Daily(day, runs, successes, attempts, median)
        }
    }

    /**
     * Stability of [nodes] over the last [days] days. The equally long period before it is compared
     * only where the user keeps that much. Null while nothing is kept.
     */
    @Synchronized fun report(today: Long, now: Long, days: Int, nodes: List<ProxyNode>): NodeReport? {
        val cfg = consent() ?: return null
        prune(today, cfg.days)
        val digest = MessageDigest.getInstance("SHA-256")
        val names = HashMap<String, ProxyNode>()
        for (node in nodes) names[key(node.subscriptionId, node.id, digest)] = node
        val current = HashMap<String, NodeReport.Tally>()
        val before = HashMap<String, NodeReport.Tally>()
        val measured = HashSet<Long>()
        val comparable = cfg.days >= days * 2
        for (age in 0 until minOf(cfg.days, if (comparable) days * 2 else days)) {
            val day = today - age
            val into = if (age < days) current else before
            read(File(dir, "day-$day")) { row ->
                if (row.time <= now && row.key in names) {
                    into.getOrPut(row.key) { NodeReport.Tally() }.add(day, row.attempts, row.successes, row.median)
                    if (age < days) measured += day
                }
            }
        }
        return NodeReport(days, minOf(days, cfg.days), measured.size, NodeReport.rank(
            current.map { (key, tally) -> tally.row(names.getValue(key), before[key], today, days) },
        ))
    }

    private fun key(subscription: String, node: String, digest: MessageDigest = MessageDigest.getInstance("SHA-256")) =
        digest.digest("${subscription.length}:$subscription$node".toByteArray(Charsets.UTF_8)).lowerHex(16)

    private fun valid(row: Run, knownKey: Boolean) =
        row.time >= 0 && (knownKey || row.key.all { it in '0'..'9' || it in 'a'..'f' }) &&
        row.attempts in 1..100 && row.successes in 0..row.attempts &&
        (row.median == null) == (row.successes == 0) &&
        (row.median == null || row.median in 1..10_000)

    private inline fun read(file: File, key: String? = null, accept: (Run) -> Unit) {
        if (!file.isFile) return
        file.useLines { lines ->
            for (line in lines.take(MAX_ROWS)) {
                val timeEnd = line.indexOf(' ')
                if (timeEnd <= 0) continue
                val keyStart = timeEnd + 1
                // Enforce the same exact key width before matching or accepting archived text.
                val keyEnd = keyStart + KEY_LENGTH
                if (line.getOrNull(keyEnd) != ' ' ||
                    (key != null && !line.regionMatches(keyStart, key, 0, KEY_LENGTH))) continue
                val attemptsEnd = line.indexOf(' ', keyEnd + 1)
                if (attemptsEnd < 0) continue
                val successesEnd = line.indexOf(' ', attemptsEnd + 1)
                if (successesEnd < 0) continue
                val time = line.substring(0, timeEnd).toLongOrNull() ?: continue
                val attempts = line.substring(keyEnd + 1, attemptsEnd).toIntOrNull() ?: continue
                val successes = line.substring(attemptsEnd + 1, successesEnd).toIntOrNull() ?: continue
                // Older rows have no transport. Keep them in the aggregate without guessing a link.
                val end = line.indexOf(' ', successesEnd + 1)
                val transport = if (end < 0) ProbeTransport.ALL else when (line.substring(end + 1)) {
                    "WIFI" -> ProbeTransport.WIFI
                    "MOBILE" -> ProbeTransport.MOBILE
                    else -> continue
                }
                val delay = line.substring(successesEnd + 1, if (end < 0) line.length else end)
                val median = if (delay == "-") null else delay.toIntOrNull() ?: continue
                val row = Run(time, key ?: line.substring(keyStart, keyEnd), attempts, successes, median, transport)
                // A filtered key already matched the full, locally generated hash and delimiter.
                if (valid(row, knownKey = key != null)) accept(row)
            }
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

    companion object {
        /** Enough for a full monthly report on any day. */
        const val MONTH = 31
        private const val MAX_ROWS = 8_192
        private const val KEY_LENGTH = 32
    }
}
