package io.weave.client.ui

import io.weave.client.domain.ExitMonogram
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class GroupRegionBucketsTest {
    private fun node(id:String,name:String,provider:String="p",hidden:Boolean=false,alias:String?=null)=
        ProxyNode(id,name,"",provider,"http",null,hidden=hidden,alias=alias)
    private fun expected(rows:List<ProxyNode>)=rows.filterNot{it.hidden}
        .mapNotNull{n->ExitMonogram.of(n.name)?.let{it to NodeRef(n.subscriptionId,n.id)}}
        .groupBy({it.first},{it.second}).toSortedMap()
    @Test fun sortsOnlyRegionKeysAndKeepsProviderIdentityDuplicatesAndOrder() {
        val rows=listOf(node("1","🇯🇵 日本","a"),node("2","USA","b"),node("1","香港","b"),
            node("2","🇯🇵 日本","c"),node("1","Japan","a"),node("3","unknown",alias="日本"),
            node("4","日本",hidden=true),node("5","Canada"))
        val result=groupRegionBuckets(rows)
        assertEquals(listOf("CA","HK","JP","US"),result.keys.toList())
        assertEquals(listOf(NodeRef("a","1"),NodeRef("c","2"),NodeRef("a","1")),result["JP"])
        assertEquals(listOf(NodeRef("b","1")),result["HK"])
        assertEquals(expected(rows).entries.toList(),result.entries.toList())
        assertEquals(6,result.values.sumOf{it.size})
    }
    @Test fun emptyHiddenAndUnknownInputsMatchLegacy() {
        for(rows in listOf(emptyList(),listOf(node("x","香港",hidden=true),node("y","unknown",alias="Tokyo")),
            listOf(node("x","🇯"),node("x","\uD83C"),node("y","Jerusalem relay")))) {
            assertTrue(groupRegionBuckets(rows).isEmpty())
        }
    }
    @Test fun oneResultRemainsIndependentOfLaterMutableInputAndNextProjection() {
        val rows=mutableListOf(node("a","Japan"),node("b","日本"));val first=groupRegionBuckets(rows)
        rows.clear();rows+=node("c","USA");val second=groupRegionBuckets(rows)
        assertEquals(mapOf("JP" to listOf(NodeRef("p","a"),NodeRef("p","b"))),first)
        assertEquals(mapOf("US" to listOf(NodeRef("p","c"))),second)
    }
    @Test fun randomizedLegacyProjectionParityInclLinkedListsAndExtendedFlags() {
        val rng=Random(8472);val labels=listOf("unknown","香港","Taiwan","🇯🇵 Hong Kong","🇦🇨","東京","日本","Singapore","USA-West","\uD800","Indonesia Jakarta","India","🇦x🇺","加拿大","Paris","Jerusalem","Seoul","frankfurt","Amsterdam","澳门","Ångström","")
        for(seed in 0 until 128){
            val count=listOf(0,1,8,17,128,512,4096)[seed%7]
            val list=List(count){i->node("id-${i%23}",labels[rng.nextInt(labels.size)],"p${rng.nextInt(5)}",rng.nextInt(4)==0,labels[rng.nextInt(labels.size)])}
            val rows=if(seed%2==0)list else java.util.LinkedList(list)
            assertEquals("seed=$seed",expected(rows).entries.toList(),groupRegionBuckets(rows).entries.toList())
        }
    }
}
