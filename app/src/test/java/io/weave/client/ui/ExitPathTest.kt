package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.CustomProxyGroup
import org.junit.Assert.assertEquals
import org.junit.Test

class ExitPathTest {
    private val words = ExitWords("Direct", "Default exit", "Automatic", "Group")
    private val names = exitNames(
        listOf(CustomProxyGroup(id = "11111111-2222-3333-4444-555555555555", name = "Work", members = emptyList())),
        listOf(ProxyNode("n1", "Tokyo 1", "JP", "sub-a", "http", null)),
    )
    private fun chain(vararg hops: String) = readableChain(hops.toList(), words, names)

    @Test fun savedGroupsAndNodesUseTheirOwnNames() {
        assertEquals(listOf("Osaka: 2", "Work", "Default exit"),
            chain("weave:fa9ea469:Osaka: 2", "group.11111111-2222-3333-4444-555555555555", "DEFAULT"))
        assertEquals(listOf("Exit", "Work"),
            chain("chain:11111111-2222-3333-4444-555555555555:weave:fa9ea469:Exit", "group.11111111-2222-3333-4444-555555555555"))
        assertEquals("Tokyo 1", exitText("node.sub-a.n1", words, names))
    }

    @Test fun internalSelectorsOnlyShowWhenNothingMoreSpecificIsKnown() {
        assertEquals(listOf("Tokyo 1", "Default exit"), chain("weave:fa9ea469:Tokyo 1", "node.sub-a.n1", "DEFAULT"))
        assertEquals(listOf("Tokyo 1"), chain("weave:fa9ea469:Tokyo 1", "sub.sub-a.auto"))
        assertEquals(listOf("Tokyo 1"), chain("weave:fa9ea469:Tokyo 1", "WEAVE-CROSS-AUTO"))
        assertEquals("Automatic", exitText("sub.sub-a.auto", words, names))
        assertEquals("Group", exitText("group.gone", words, names))
    }

    @Test fun builtInExitsAndUnknownNamesStayRecognizable() {
        assertEquals(listOf("Direct"), chain("DIRECT"))
        assertEquals(listOf("Direct", "Default exit"), chain("WEAVE-DIRECT", "DEFAULT"))
        assertEquals(listOf("REJECT"), chain("REJECT"))
        assertEquals(listOf("Imported name"), chain("Imported name"))
        assertEquals(emptyList<String>(), chain())
    }
}
