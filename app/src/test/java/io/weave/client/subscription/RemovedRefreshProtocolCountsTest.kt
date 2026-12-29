package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test

class RemovedRefreshProtocolCountsTest {
    private fun oracle(before:List<StoredNode>, after:List<ParsedNode>):List<StoredNode> {
        val remaining=after.toMutableList()
        return before.numberedAs(after).filterNot { remaining.remove(ParsedNode(it.name,it.protocol)) }
    }
    @Test fun exactCaseAndProtocolKeySeparatorsAreNotConflated() {
        val before=listOf(StoredNode("1","a:b","c"),StoredNode("2","a","b:c"),
            StoredNode("3","x","HTTP"),StoredNode("4","x","http"),
            StoredNode("5","東京\u0000\uD800","proto"),StoredNode("6","x","http"))
        val after=listOf(ParsedNode("x","http"),ParsedNode("a","b:c"),ParsedNode("東京\u0000\uD800","proto"))
        val actual=removedByRefresh(before,after)
        assertEquals(listOf("1","3","6"),actual.map{it.id})
        listOf(0,2,5).zip(actual).forEach{(i,node)->assertSame(before[i],node)}
    }
    @Test fun numberedLegacyRowsRetainIdsAndCopyOnlyMigratedIdentity() {
        val before=listOf(StoredNode("first","Tokyo","http"),StoredNode("second","Tokyo","http"),StoredNode("third","Other","ss"))
        val after=listOf(ParsedNode("Tokyo (2)","http"),ParsedNode("third","ss"))
        val actual=removedByRefresh(before,after)
        assertEquals(oracle(before,after),actual)
        assertEquals(listOf("first","third"),actual.map{it.id})
        assertSame(before[0],actual[0]);assertSame(before[2],actual[1])
    }
    @Test fun completeAndSubsequencePathsPreserveExistingReturnedIdentity() {
        val rows=List(4096){StoredNode("$it","name-$it",if(it%2==0)"ss" else "http")}
        val removed=removedByRefresh(rows,emptyList())
        assertEquals(rows,removed);rows.zip(removed).forEach{(a,b)->assertSame(a,b)}
        assertTrue(removedByRefresh(rows,rows.map{ParsedNode(it.name,it.protocol)}+ParsedNode("new","ss")).isEmpty())
        assertTrue(removedByRefresh(emptyList(),rows.map{ParsedNode(it.name,it.protocol)}).isEmpty())
    }
}
