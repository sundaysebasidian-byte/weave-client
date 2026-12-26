package io.weave.client.core.diagnostics
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
internal class PriorOwnerCache(val revision: Long = -1L) {
    private data class Entry(val start: String, val uid: Int)
    private class Session {
        val entries = LinkedHashMap<String, Entry>(128, 0.75f, true)
        @Volatile var requested = false
        @Volatile var answers: RecordedFakeIps? = null
    }

    private val loading = Mutex()
    @Volatile private var session: Session? = Session()

    // Merely mark the first frame. The next read can consult the private controller once.
    fun requestAnswers() { session?.requested = true }
    val needsAnswers get() = session?.let { it.requested && it.answers == null } == true
    val answers get() = session?.answers

    suspend fun loadAnswers(read: suspend () -> NetworkRecord) {
        loading.withLock {
            val current = session ?: return
            if (current.requested && current.answers == null) current.answers = RecordedFakeIps(read())
        }
    }

    // Only IO readers take this lock. An app-close read can overlap a display refresh.
    @Synchronized
    fun resolve(id: String, start: String, lookup: (Instant) -> Int?): Int {
        val current = session ?: return 0
        val entries = current.entries
        entries[id]?.takeIf { it.start == start }?.let { return it.uid }
        val started = ConnectionStartTime.parse(start) ?: return 0
        val uid = lookup(started)?.coerceAtLeast(0) ?: return 0 // null defers work to a later frame
        if (session !== current) return 0
        if (entries.size >= 8192) entries.remove(entries.keys.first())
        entries[id] = Entry(start, uid)
        return uid
    }

    fun stop() { session = null }
}
