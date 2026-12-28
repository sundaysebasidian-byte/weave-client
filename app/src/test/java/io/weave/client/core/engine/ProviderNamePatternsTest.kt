package io.weave.client.core.engine
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
class ProviderNamePatternsTest {
    private fun exactBody(value:String)=buildString{value.forEach{character->if(character in "\\.^$|?*+()[]{}")append('\\');append(character)}}
    private fun former(names:Map<String,List<String>>):String? {
        val expressions=names.filterValues{it.isNotEmpty()}.map{(id,entries)->exactBody(mihomoNodePrefix(id))+entries.joinToString("|","(?:",")"){exactBody(it)}}
        return if(expressions.isEmpty())null else expressions.joinToString("|","^(?:",")$")
    }
    @Test fun everyUtf16UnitAndOrderedGroupMatchesOldLiteralExpression() {
        for(code in 0..65535){val n=linkedMapOf("abcdef12-provider" to listOf("a${code.toChar()}b"),"ignored" to emptyList());assertEquals(former(n),providerExclusionRegex(n))}
        val random=Random(19968);val tokens=listOf("abc","x|[^$]","\"", "\\", "\n", "\u0085","\u2028","\u2029","𠀀🚀","\uD800","\uDC00","香港","")
        repeat(5_000){seed->val names=linkedMapOf<String,List<String>>();repeat(seed%9){i->val id=List(random.nextInt(0,6)){tokens[random.nextInt(tokens.size)]}.joinToString("")+i;names[id]=List(random.nextInt(0,20)){List(random.nextInt(0,8)){tokens[random.nextInt(tokens.size)]}.joinToString("")}};assertEquals(former(names),providerExclusionRegex(names))}
    }
    @Test fun duplicatesEmptyProvidersAndGlobCharactersRemainLiteralAndOrdered() {
        val names=linkedMapOf("ignored" to emptyList(),"abcdef12-provider" to listOf("a.b","x|y","a.b",""),"second" to listOf("[foo]*"))
        assertEquals(former(names),providerExclusionRegex(names))
        assertNull(providerExclusionRegex(emptyMap()));assertNull(providerExclusionRegex(mapOf("one" to emptyList())))
    }
}
