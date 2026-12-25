package io.weave.client.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveExitReaderTest {
    private fun group(type: String, now: String, vararg members: String) = """{"type":"$type","now":"$now","proxies":[${members.joinToString(",")}]}"""
    private fun member(name: String, type: String = "Shadowsocks", delay: Int = 42) =
        """{"name":"$name","title":"$name","subtitle":"x","type":"$type","delay":$delay}"""

    private fun read(vararg groups: Pair<String, String>) = groups.toMap().let { map -> LiveExitReader.read(map::get) }

    private val node = "weave:3f2a0000:香港 01"
    private val fixed = "node.3f2a.77" to group("Selector", node, member("weave:3f2a0000:日本", delay = 9), member(node))

    @Test fun everySelectionEndsAtTheNodeCarryingTraffic() {
        val expected = LiveExit("香港 01", "Shadowsocks", 42, node)
        assertEquals("automatic", expected, read(
            "DEFAULT" to group("Selector", "sub.3f2a.auto"), "sub.3f2a.auto" to group("URLTest", node, member(node)),
        ))
        assertEquals("fixed", expected, read("DEFAULT" to group("Selector", "node.3f2a.77"), fixed))
        assertEquals("select group", expected, read(
            "DEFAULT" to group("Selector", "group.9c1e"),
            "group.9c1e" to group("Selector", "node.3f2a.77", member("node.3f2a.77", "Selector")), fixed,
        ))
        assertEquals("nested groups", expected, read(
            "DEFAULT" to group("Selector", "group.9c1e"), "group.9c1e" to group("Fallback", "group.55aa"),
            "group.55aa" to group("URLTest", node, member(node)),
        ))
        assertEquals("chain", expected.copy(coreName = "chain:9c1e:$node"), read(
            "DEFAULT" to group("Selector", "group.9c1e"),
            "group.9c1e" to group("URLTest", "chain:9c1e:$node", member("chain:9c1e:$node")),
        ))
    }

    @Test fun internalIdsAreNeverPresentedAsANode() {
        for (groups in listOf(
            arrayOf("DEFAULT" to group("Selector", "sub.3f2a.auto"), "sub.3f2a.auto" to group("LoadBalance", "", member(node))),
            arrayOf("DEFAULT" to group("Selector", "WEAVE-DIRECT")),
            arrayOf("DEFAULT" to group("Selector", "group.9c1e")),
            arrayOf("DEFAULT" to group("Selector", "group.a"), "group.a" to group("Selector", "group.b"), "group.b" to group("Selector", "group.a")),
        )) assertEquals("", read(*groups)?.name)
        assertNull(read())
        assertNull(read("DEFAULT" to group("Selector", "")))
        assertNull(read("DEFAULT" to "{\"now\":"))
    }

    @Test fun scannerHandlesOrderEscapesAndCompatibleShapes() {
        fun scan(json: String) = ActiveMemberScanner.scan(json)?.let { Triple(it.now, it.type, it.delay) }
        val expected = Triple("a\"b\\c&\n", "Vless", 7)
        val escaped = "a\\\"b\\\\c\\u0026\\n"
        val row = """{ "type" : "Vless", "extra":{"name":"x","list":[1,"]}",{}]}, "delay" : 7 , "name":"$escaped" }"""
        assertEquals(expected, scan("""{"now":"$escaped","proxies":["plain",{},$row]}"""))
        assertEquals(expected, scan("""{"proxies":[$row],"now":"$escaped"}"""))
        assertEquals(expected, scan("""{"now":"$escaped","proxies":null,"all":[$row]}"""))
        // A group entry with the same name is not the node.
        assertEquals(Triple("n", "", null), scan("""{"now":"n","proxies":[{"name":"n","type":"Selector","isGroup":true}]}"""))
        for (broken in listOf("", "null", "[]", "{", """{"now":"n","proxies":[{"name":"n"""", """{"now" "n"}""")) {
            assertNull(broken, ActiveMemberScanner.scan(broken))
        }
    }
}
