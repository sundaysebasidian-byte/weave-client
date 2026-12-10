package io.weave.client.ui

/**
 * A regex paired with a fixed substring that every match must contain. Checking that substring
 * first lets the many translation patterns skip text they can never match, which is most text.
 */
internal class GatedRegex(pattern: String) {
    val regex = Regex(pattern)
    private val literal: String? = requiredLiteral(pattern)
    private val literalMask: Long = literal?.let(::charMask) ?: 0L

    fun matchEntire(text: String): MatchResult? {
        if (literal != null) {
            // One AND rules out most text before a substring search: every literal char must occur.
            if (literalMask and textMask(text).inv() != 0L) return null
            if (!text.contains(literal)) return null
        }
        return regex.matchEntire(text)
    }
}

/** A 64-bit summary of which chars occur; a char that occurs always sets its bit. */
private fun charMask(text: String): Long {
    var mask = 0L
    for (index in text.indices) mask = mask or (1L shl (text[index].code and 63))
    return mask
}

private class MaskMemo {
    var text: String? = null
    var mask = 0L
}

private val MASK_MEMO = ThreadLocal.withInitial(::MaskMemo)

/** Translation tries many patterns on the same string in a row; summarize it once. */
private fun textMask(text: String): Long {
    val memo = MASK_MEMO.get()!!
    if (memo.text !== text) {
        memo.mask = charMask(text)
        memo.text = text
    }
    return memo.mask
}

/**
 * The longest run of plain characters that every match of [pattern] contains, or null when the
 * pattern is not simple enough to be sure. Only characters outside groups and character classes,
 * without a quantifier after them, count. Top-level alternation, flags and lookarounds give up,
 * since a flag such as case-insensitivity would let a match differ from the literal text.
 */
internal fun requiredLiteral(pattern: String): String? {
    var best = ""
    val run = StringBuilder()
    var depth = 0
    var index = 0
    fun endRun() {
        if (run.length > best.length) best = run.toString()
        run.setLength(0)
    }
    while (index < pattern.length) {
        val c = pattern[index]
        when {
            c == '\\' -> {
                if (index + 1 >= pattern.length) return null
                val escaped = pattern[index + 1]
                index += 2
                // \d, \s, \Q, \p and friends are classes or modes; only escaped punctuation is literal.
                if (escaped.isLetterOrDigit()) {
                    endRun()
                    if (escaped == 'Q' || escaped == 'E') return null
                    // \uXXXX, \xHH, \0ooo, \cX, \N{..} and \k<..> carry unbraced arguments that are
                    // not literal text; give up rather than mistake them for a required substring.
                    if (escaped in "ux0cNk") return null
                    // \p{...} and \x{...} carry a braced argument.
                    if (index < pattern.length && pattern[index] == '{') {
                        val close = pattern.indexOf('}', index)
                        if (close < 0) return null
                        index = close + 1
                    }
                    if (depth == 0) skipQuantifier(pattern, index)?.let { index = it }
                    continue
                }
                if (depth == 0) appendLiteral(run, escaped, pattern, index, ::endRun)?.let { index = it }
                continue
            }
            c == '[' -> {
                endRun()
                index = classEnd(pattern, index) ?: return null
                continue
            }
            c == '(' -> {
                if (index + 1 < pattern.length && pattern[index + 1] == '?') {
                    // A non-capturing group is still just a group; flags and lookarounds are not.
                    if (index + 2 >= pattern.length || pattern[index + 2] != ':') return null
                    index++
                }
                endRun()
                depth++
            }
            c == ')' -> {
                if (depth == 0) return null
                depth--
                endRun()
            }
            c == '|' -> if (depth == 0) return null
            c == '^' || c == '$' || c == '.' -> endRun()
            c == '*' || c == '+' || c == '?' || c == '{' -> endRun()
            depth == 0 -> {
                appendLiteral(run, c, pattern, index + 1, ::endRun)?.let { index = it; continue }
            }
        }
        index++
    }
    if (depth != 0) return null
    endRun()
    return best.ifEmpty { null }
}

/** Appends [c] unless a quantifier follows it; returns the index after any quantifier skipped. */
private fun appendLiteral(run: StringBuilder, c: Char, pattern: String, next: Int, endRun: () -> Unit): Int? {
    val quantified = next < pattern.length && pattern[next].let { it == '*' || it == '+' || it == '?' || it == '{' }
    if (quantified) {
        endRun()
        return skipQuantifier(pattern, next) ?: next
    }
    run.append(c)
    return next
}

private fun skipQuantifier(pattern: String, at: Int): Int? {
    if (at >= pattern.length) return null
    var index = when (pattern[at]) {
        '*', '+', '?' -> at + 1
        '{' -> pattern.indexOf('}', at).takeIf { it > 0 }?.plus(1) ?: return null
        else -> return null
    }
    // Lazy and possessive suffixes.
    if (index < pattern.length && (pattern[index] == '?' || pattern[index] == '+')) index++
    return index
}

private fun classEnd(pattern: String, open: Int): Int? {
    var index = open + 1
    if (index < pattern.length && pattern[index] == '^') index++
    if (index < pattern.length && pattern[index] == ']') index++
    while (index < pattern.length) {
        when (pattern[index]) {
            '\\' -> index += 2
            '[' -> return null
            ']' -> {
                // A quantifier after the class belongs to it, not to the next literal.
                return skipQuantifier(pattern, index + 1) ?: (index + 1)
            }
            else -> index++
        }
    }
    return null
}
