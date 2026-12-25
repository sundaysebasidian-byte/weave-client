package io.weave.client.core.engine

/** [name] is blank while no single node carries the default route (load balancing, direct mode). */
internal data class LiveExit(
    val name: String, val protocol: String, val delay: Int?,
    /** The core's own name for the node, only for matching its other reports. Never shown. */
    val coreName: String = "",
)

/** Follows the running selection from the default group down to the node that carries traffic. */
internal object LiveExitReader {
    private const val DEFAULT_GROUP = "DEFAULT"

    /** Provider nodes carry this prefix; a chain adds its own in front. Anything else is a group. */
    private val NODE_PREFIX = Regex("""^(?:chain:[^:]+:)?weave:[^:]+:""")

    fun read(query: (String) -> String?): LiveExit? {
        var group = ActiveMemberScanner.scan(query(DEFAULT_GROUP) ?: return null) ?: return null
        if (group.now.isBlank()) return null
        val visited = hashSetOf(DEFAULT_GROUP)
        while (!NODE_PREFIX.containsMatchIn(group.now) && visited.add(group.now)) {
            group = query(group.now)?.let(ActiveMemberScanner::scan) ?: break
        }
        // The configuration's own group ids must never reach a screen, notification or widget.
        val name = NODE_PREFIX.find(group.now)?.let { group.now.substring(it.value.length) }.orEmpty()
        return LiveExit(
            name = name,
            protocol = group.type.takeIf(String::isNotBlank) ?: "Mihomo",
            delay = LatencySamplePolicy.sanitize(group.delay),
            coreName = group.now.takeIf { name.isNotEmpty() }.orEmpty(),
        )
    }
}

/**
 * Reads only the selected member of a group from the core's JSON. A group repeats every node of
 * its subscription and this runs every few seconds while the screen is on, so building the whole
 * object tree to look at one entry is mostly garbage.
 */
internal class ActiveMemberScanner private constructor(private val json: String) {
    class Selection(val now: String, val type: String, val delay: Int?)

    private var index = 0
    private var now = ""
    private var type = ""
    private var delay: Int? = null

    private fun read(): Selection {
        // The core writes `now` before the members; remember their place in case it does not.
        val deferred = ArrayList<Int>(2)
        run {
            members { key ->
                when (key) {
                    "now" -> now = stringOrEmpty()
                    "proxies", "all" -> if (now.isEmpty()) {
                        deferred += index
                        skipValue()
                    } else if (findSelected()) {
                        return@run
                    }
                    else -> skipValue()
                }
            }
            if (now.isNotEmpty()) for (position in deferred) {
                index = position
                if (findSelected()) break
            }
        }
        return Selection(now, type, delay)
    }

    private fun findSelected(): Boolean {
        if (peek() != '[') {
            skipValue()
            return false
        }
        index++
        if (peek() == ']') {
            index++
            return false
        }
        while (true) {
            if (peek() == '{') {
                var matches = false
                var isGroup = false
                var typeAt = -1
                var memberDelay: Int? = null
                members { key ->
                    when (key) {
                        "name" -> matches = matchesNow()
                        "type" -> {
                            typeAt = index
                            skipValue()
                        }
                        "delay" -> memberDelay = number()
                        "isGroup" -> isGroup = literal() == "true"
                        else -> skipValue()
                    }
                }
                if (matches && !isGroup) {
                    if (typeAt >= 0) {
                        index = typeAt
                        type = stringOrEmpty()
                    }
                    delay = memberDelay
                    return true
                }
            } else {
                skipValue()
            }
            if (next() == ']') return false
        }
    }

    private inline fun members(onMember: (String) -> Unit) {
        require(next() == '{')
        if (peek() == '}') {
            index++
            return
        }
        while (true) {
            val key = string()
            require(next() == ':')
            onMember(key)
            when (next()) {
                ',' -> continue
                '}' -> return
                else -> throw IllegalArgumentException()
            }
        }
    }

    private fun peek(): Char {
        while (json[index] <= ' ') index++
        return json[index]
    }

    private fun next(): Char = peek().also { index++ }

    private fun stringOrEmpty(): String = if (peek() == '"') string() else "".also { skipValue() }

    /** Compares in place; most members are not the selected one. */
    private fun matchesNow(): Boolean {
        if (peek() != '"') {
            skipValue()
            return false
        }
        val start = index + 1
        val end = start + now.length
        if (end < json.length && json[end] == '"' && json.startsWith(now, start) && '\\' !in now) {
            index = end + 1
            return true
        }
        val escaped = skipString()
        if (!escaped) return false
        index = start - 1
        return string() == now
    }

    /** Returns whether the string contained an escape. */
    private fun skipString(): Boolean {
        index++
        var escaped = false
        while (true) {
            when (json[index++]) {
                '"' -> return escaped
                '\\' -> {
                    escaped = true
                    index++
                }
            }
        }
    }

    private fun string(): String {
        require(peek() == '"')
        val start = index + 1
        if (!skipString()) return json.substring(start, index - 1)
        val end = index - 1
        val text = StringBuilder(end - start)
        var position = start
        while (position < end) {
            val char = json[position++]
            if (char != '\\') {
                text.append(char)
                continue
            }
            when (val escape = json[position++]) {
                'n' -> text.append('\n')
                't' -> text.append('\t')
                'r' -> text.append('\r')
                'b' -> text.append('\b')
                'f' -> text.append('\u000c')
                'u' -> {
                    text.append(json.substring(position, position + 4).toInt(16).toChar())
                    position += 4
                }
                else -> text.append(escape)
            }
        }
        return text.toString()
    }

    private fun literal(): String {
        peek()
        val start = index
        while (json[index].let { it != ',' && it != '}' && it != ']' && it > ' ' }) index++
        return json.substring(start, index)
    }

    private fun number(): Int? = if (peek() == '"') null.also { skipValue() } else literal().toDoubleOrNull()?.toInt()

    private fun skipValue() {
        when (peek()) {
            '"' -> skipString()
            '{', '[' -> {
                var depth = 0
                do {
                    when (json[index]) {
                        '"' -> {
                            skipString()
                            continue
                        }
                        '{', '[' -> depth++
                        '}', ']' -> depth--
                    }
                    index++
                } while (depth > 0)
            }
            else -> literal()
        }
    }

    companion object {
        /** A malformed answer from the core reads as "unknown", never as an exception. */
        fun scan(json: String): Selection? = try {
            ActiveMemberScanner(json).read()
        } catch (_: IndexOutOfBoundsException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
