package io.weave.client.ui

/** Intrinsic width is independent of the available slot width. Skip empty and freely wrapping words. */
internal inline fun widestUnbreakableWord(text: String, measure: (String) -> Int): Int {
    var widest = 0
    var start = 0
    var free = false
    for (i in 0..text.length) {
        if (i == text.length || text[i] == ' ' || text[i] == '\u00A0' || text[i] == '\n') {
            if (!free && i > start) widest = maxOf(widest, measure(text.substring(start, i)))
            start = i + 1
            free = false
        } else if (!free) {
            free = breaksAnywhere(text[i])
        }
    }
    return widest
}

private fun breaksAnywhere(char: Char): Boolean = when (Character.UnicodeScript.of(char.code)) {
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> true
    else -> false
}
