package io.weave.client.core.engine

import org.junit.Assert.*
import org.junit.Test

class SiblingDialerStackRegressionTest {
    private fun node(id:String,target:String?=null):Map<String,Any?> = linkedMapOf<String,Any?>("name" to id,"type" to "ss").apply {
        if(target!=null)put("dialer-proxy",target)
    }
    @Test fun longSiblingPathIsStackSafeAndAliasesArePublishedDeepestFirst(){
        val count=10_000
        val rows=List(count){i->node("n$i",if(i+1<count)"n"+(i+1) else null)}
        val resolver=SiblingDialers("p:",rows)
        val resolved=resolver.resolve();val aliases=resolver.outbounds
        assertEquals(count,resolved.size);assertEquals(count-1,aliases.size)
        for(i in rows.indices){
            assertEquals("n$i",resolved[i]["name"])
            if(i+1<count)assertEquals("dialer:p:n"+(i+1),resolved[i]["dialer-proxy"])
            else assertFalse(resolved[i].containsKey("dialer-proxy"))
        }
        for(i in aliases.indices){
            val original=count-1-i
            assertEquals("dialer:p:n$original",aliases[i]["name"])
            if(original+1<count)assertEquals("dialer:p:n"+(original+1),aliases[i]["dialer-proxy"])
            else assertFalse(aliases[i].containsKey("dialer-proxy"))
        }
    }
    @Test fun cyclesUnknownNamesFirstDuplicateAndSharedTailRetainFormerExactScope(){
        val rows=listOf(node("A","B"),node("B","A"),node("C","C"),node("D","missing"),
            node("E","tail"),node("F","tail"),node("tail"),node("tail","unknown"))
        val resolver=SiblingDialers("p:",rows)
        val result=resolver.resolve()
        assertEquals(listOf("dialer:p:B","dialer:p:A","C","missing","dialer:p:tail","dialer:p:tail",null,"unknown"),result.map{it["dialer-proxy"]})
        assertEquals(listOf(node("dialer:p:B","A"),node("dialer:p:A","B"),node("dialer:p:tail")),resolver.outbounds)
        val plain=listOf(node("plain"),node("plain"))
        assertSame(plain,SiblingDialers("p:",plain).resolve())
    }
}
