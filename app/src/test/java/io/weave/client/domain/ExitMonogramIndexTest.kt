package io.weave.client.domain
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class ExitMonogramIndexTest {
    private val aliases=listOf("香港","hong kong","hongkong","台湾","臺灣","台灣","taiwan","日本","japan","tokyo","东京","osaka","大阪","新加坡","singapore","美国","美國","united states","usa","los angeles","洛杉矶","san jose","seattle","韩国","韓國","korea","首尔","seoul","英国","英國","united kingdom","london","伦敦","德国","德國","germany","frankfurt","法兰克福","法国","法國","france","paris","荷兰","荷蘭","netherlands","amsterdam","加拿大","canada","澳大利亚","澳洲","australia","sydney","印度尼西亚","印度尼西亞","印尼","雅加达","雅加達","indonesia","jakarta","印度","india","澳门","澳門","macau","macao")
    @Test fun matchesFormerPriorityAndUnicodeBoundariesAcrossEveryAliasAndPair() {
        val separators=listOf(" ","-","_",".","|","1","a","́","İ","🚀","")
        var cases=0
        fun eq(value:String){assertEquals(value,FormerExitMonogram.of(value),ExitMonogram.of(value));cases++}
        for(a in aliases)for(s in separators){eq(s+a+s);eq(a.uppercase()+s+"x");eq("x"+s+a)}
        for(a in aliases)for(b in aliases){eq(a+" | "+b);eq(b+"_"+a)}
        val r=Random(19966)
        val tokens=aliases+separators+listOf(" 🇯🇵 ","🇭🇰","🇯x🇵","\uD83C","\uD800","\uDC00","印度尼西亚","Jerusalem","Indiana","Straße","Σ"," İ ","😀")
        repeat(20_000){eq(List(r.nextInt(0,12)){tokens[r.nextInt(tokens.size)]}.joinToString(""))}
        assertTrue(cases>28_000)
    }
}

/**
 * A two-letter region code for the exit monogram on Home, read from the node name the user's
 * subscription provides. Flag emoji win, then well-known region names; anything else has no
 * monogram and Home shows a route glyph instead of guessing. The keywords are matching data, not
 * UI copy.
 */
private object FormerExitMonogram {
    fun of(name: String): String? {
        var previous = -1
        var offset = 0
        while (offset < name.length) {
            val point = Character.codePointAt(name, offset)
            if (previous in REGIONAL_A..REGIONAL_Z && point in REGIONAL_A..REGIONAL_Z) {
                return "${'A' + (previous - REGIONAL_A)}${'A' + (point - REGIONAL_A)}"
            }
            previous = point
            offset += Character.charCount(point)
        }
        val lower = name.lowercase().replace('_', ' ').replace('-', ' ')
        return regions.firstOrNull { (_, keys) -> keys.any { containsKeyword(lower, it) } }?.first
    }

    private const val REGIONAL_A = 0x1F1E6
    private const val REGIONAL_Z = 0x1F1FF

    /** Latin keywords match whole words only, so "usa" never matches inside "jerusalem". */
    private fun containsKeyword(text: String, word: String): Boolean {
        var at = text.indexOf(word)
        if (word[0].code >= 128) return at >= 0 // All current CJK aliases are literal substrings.
        while (at >= 0) {
            val end = at + word.length
            if ((at == 0 || text[at - 1] !in 'a'..'z') &&
                (end == text.length || text[end] !in 'a'..'z')) return true
            at = text.indexOf(word, at + 1)
        }
        return false
    }

    private val regions by lazy {
        listOf(
            "HK" to listOf("香港", "hong kong", "hongkong"),
            "TW" to listOf("台湾", "臺灣", "台灣", "taiwan"),
            "JP" to listOf("日本", "japan", "tokyo", "东京", "osaka", "大阪"),
            "SG" to listOf("新加坡", "singapore"),
            "US" to listOf("美国", "美國", "united states", "usa", "los angeles", "洛杉矶", "san jose", "seattle"),
            "KR" to listOf("韩国", "韓國", "korea", "首尔", "seoul"),
            "GB" to listOf("英国", "英國", "united kingdom", "london", "伦敦"),
            "DE" to listOf("德国", "德國", "germany", "frankfurt", "法兰克福"),
            "FR" to listOf("法国", "法國", "france", "paris"),
            "NL" to listOf("荷兰", "荷蘭", "netherlands", "amsterdam"),
            "CA" to listOf("加拿大", "canada"),
            "AU" to listOf("澳大利亚", "澳洲", "australia", "sydney"),
            // Before India: the Chinese name of Indonesia starts with that of India.
            "ID" to listOf("印度尼西亚", "印度尼西亞", "印尼", "雅加达", "雅加達", "indonesia", "jakarta"),
            "IN" to listOf("印度", "india"),
            "MO" to listOf("澳门", "澳門", "macau", "macao"),
        )
    }
}
