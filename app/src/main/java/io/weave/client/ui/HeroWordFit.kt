package io.weave.client.ui

/** Measure the non-wrapping runs that can force a headline to split mid-word.
 * CJK neighbors may wrap; they do not make an embedded product name breakable.
 * NBSP and narrow NBSP keep their two neighbors together, unlike a normal space.
 */
internal inline fun widestUnbreakableWord(text: String, measure: (String) -> Int): Int {
    var widest = 0
    var start = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val next = i + Character.charCount(cp)
        if (cp == 0x20 || cp == 0x09 || cp == 0x0A || cp == 0x0D || cp == 0x200B) {
            if (i > start) widest = maxOf(widest, measure(text.substring(start, i)))
            start = next
        } else if (breaksAnywhere(cp)) {
            if (!joinsPrevious(text, i)) {
                if (i > start) widest = maxOf(widest, measure(text.substring(start, i)))
                start = i
            }
            if (!joinsNext(text, next)) {
                if (start < i) widest = maxOf(widest, measure(text.substring(start, next)))
                start = next
            }
        }
        i = next
    }
    if (start < i) widest = maxOf(widest, measure(text.substring(start, i)))
    return widest
}

private fun joinsPrevious(text: String, index: Int) = index > 0 && nonBreaking(text[index - 1])
private fun joinsNext(text: String, index: Int) = index < text.length && nonBreaking(text[index])
private fun nonBreaking(c: Char) = c == '\u00A0' || c == '\u202F' || c == '\u2060'
private fun breaksAnywhere(cp: Int): Boolean = cp >= 0x2E80 && when (Character.UnicodeScript.of(cp)) {
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> true
    else -> false
}
