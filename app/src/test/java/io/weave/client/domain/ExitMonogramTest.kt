package io.weave.client.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExitMonogramTest {
    @Test
    fun `flag emoji wins over the name`() {
        assertEquals("JP", ExitMonogram.of("🇯🇵 香港 02"))
    }

    @Test
    fun `chinese and english region names map to codes`() {
        assertEquals("HK", ExitMonogram.of("香港 02"))
        assertEquals("TW", ExitMonogram.of("台灣-05"))
        assertEquals("SG", ExitMonogram.of("Singapore 03 | Hysteria2"))
        assertEquals("US", ExitMonogram.of("USA West"))
    }

    @Test
    fun `indonesia is not read as india`() {
        for (name in listOf("印度尼西亚 01", "印度尼西亞-雅加達", "印尼 IEPL", "Indonesia Jakarta")) {
            assertEquals(name, "ID", ExitMonogram.of(name))
        }
        assertEquals("IN", ExitMonogram.of("印度 孟买 01"))
        assertEquals("IN", ExitMonogram.of("India 02"))
    }

    @Test
    fun `latin keywords match whole words only`() {
        assertNull(ExitMonogram.of("Jerusalem relay"))
        assertNull(ExitMonogram.of("Indiana 1"))
    }

    @Test
    fun `regional indicators must be adjacent and keyword priority is unchanged`() {
        assertEquals("HK", ExitMonogram.of("PARIS to 香港"))
        assertEquals("HK", ExitMonogram.of("🇯x🇵 香港"))
        assertEquals("JP", ExitMonogram.of("🚩🇯🇵" + "x".repeat(300)))
        assertNull(ExitMonogram.of("🇯"))
        assertNull(ExitMonogram.of("\uD83C"))
        assertNull(ExitMonogram.of("🇯-🇵"))
    }

    @Test
    fun `unknown names get no monogram`() {
        assertNull(ExitMonogram.of("自动选择"))
        assertNull(ExitMonogram.of(""))
    }
}
