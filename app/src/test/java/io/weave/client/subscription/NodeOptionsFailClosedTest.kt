package io.weave.client.subscription

import io.weave.client.routing.*
import org.junit.Assert.*
import org.junit.Test

class NodeOptionsFailClosedTest {
    private val base=SubscriptionOptions(userAgent="Fixture",retryViaProxy=true,hiddenWords=listOf("blocked"))
    private val nodeA=StoredNode("a","ordinary","ss")
    private val nodeB=StoredNode("b","blocked 2x","ss")
    private val nodeC=StoredNode("c","third 3x","ss")
    private val indexed=listOf(nodeA,nodeB,nodeC).associateBy(StoredNode::id)
    private val rows=indexed.values.map { mapOf<String,Any?>("name" to it.name) }
    private fun source(options:SubscriptionOptions=base,unreadable:Boolean=false)=
        StoredSubscription("fixture","Fixture",3,SubscriptionFormat.CLASH_YAML,indexed.values.toList(),true,
            options=options,optionsUnreadable=unreadable)

    @Test fun declaredWrongShapesCannotBecomeEmptyOrCoercedRestrictions(){
        for(bad in listOf("text",42,listOf("wrong"),true)){
            assertThrows(IllegalArgumentException::class.java){base.withNodeOptionFields(bad,null,null)}
        }
        for(bad in listOf("hidden",42,mapOf("a" to true),false,listOf(42),listOf(null))){
            assertThrows(IllegalArgumentException::class.java){base.withNodeOptionFields(null,bad,null)}
        }
        for(bad in listOf("2",true,Double.NaN,Double.POSITIVE_INFINITY,0,-1)){
            assertThrows(IllegalArgumentException::class.java){base.withNodeOptionFields(null,null,bad)}
        }
        for(bad in listOf(mapOf("a" to 42),mapOf("a" to null),mapOf(42 to "x"))){
            assertThrows(IllegalArgumentException::class.java){base.withNodeOptionFields(bad,null,null)}
        }
    }
    @Test fun missingLegacyFieldsAndExactCanonicalTypesPreserveBaseChoices(){
        assertEquals(base,base.withNodeOptionFields(null,null,null))
        val options=base.withNodeOptionFields(linkedMapOf("a" to "My exit"),listOf("a","a","c"),2)
        assertEquals(base.copy(aliases=mapOf("a" to "My exit"),hiddenIds=setOf("a","c"),maxMultiplier=2.0),options)
        assertEquals(base.copy(maxMultiplier=1.25),base.withNodeOptionFields(emptyMap<String,String>(),emptyList<String>(),1.25))
    }
    @Test fun unreadableOptionsExcludeEveryAutomaticCandidateWithoutLoadingIndex(){
        val invalid=source(SubscriptionOptions.DEFAULT,true)
        assertTrue(indexed.values.all(invalid::excludesAutomatic))
        assertEquals(rows.map { it["name"] },invalid.automaticExcludedNames(rows){error("No index needed")})
        assertEquals(nodeA,indexed["a"]) // Explicit fixed lookup retains the original stored identity.
        val healthy=source(SubscriptionOptions.DEFAULT)
        assertFalse(indexed.values.any(healthy::excludesAutomatic))
        assertTrue(healthy.automaticExcludedNames(rows){error("No selected hidden IDs")}.isEmpty())
    }
    @Test fun validHiddenIdsLiteralWordsAndMultiplierUseTheSameAutomaticSemantics(){
        val edited=source(base.copy(hiddenIds=setOf("a"),maxMultiplier=2.0))
        assertTrue(indexed.values.all(edited::excludesAutomatic))
        assertEquals(rows.map{it["name"]},edited.automaticExcludedNames(rows){indexed})
        val partial=source(base.copy(maxMultiplier=2.0))
        assertFalse(partial.excludesAutomatic(nodeA))
        assertEquals(listOf(nodeB.name,nodeC.name),partial.automaticExcludedNames(rows){error("No hidden IDs")})
    }
    @Test fun automaticAndDynamicGroupsFailClosedButManualSelectStillOwnsExplicitMembers() {
        val invalid=source(SubscriptionOptions.DEFAULT,true)
        val healthy=source(SubscriptionOptions.DEFAULT)
        val refs=indexed.values.map { NodeRef(invalid.id,it.id) }
        val automatic=CustomProxyGroup(name="Auto",members=refs)
        val selected=automatic.copy(strategy=CustomGroupStrategy.SELECT)
        val dynamic=CustomProxyGroup(name="Dynamic",members=emptyList(),memberFilter=MemberFilter(invalid.id))
        assertTrue(automatic.eligibleForAutomaticUse { invalid.excludesAutomatic(indexed.getValue(it.nodeId)) }.members.isEmpty())
        assertSame(selected,selected.eligibleForAutomaticUse { invalid.excludesAutomatic(indexed.getValue(it.nodeId)) })
        fun graph(item:StoredSubscription)=GroupMemberGraph(listOf(dynamic)){id->
            if(id==item.id)indexed.mapValues{(_,node)->GroupNode(node.id,node.name,node.protocol,item.excludesAutomatic(node))}else emptyMap()
        }
        assertNull(graph(invalid).resolve(dynamic.id))
        assertEquals(refs,graph(healthy).resolve(dynamic.id)?.group?.members)
    }

}
