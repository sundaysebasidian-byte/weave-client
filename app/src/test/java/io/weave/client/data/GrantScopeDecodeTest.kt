package io.weave.client.data
import io.weave.client.routing.NodeRef
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class GrantScopeDecodeTest {
    private val jsonNull = Any()
    private val group = "a23d5214-1324-4ddc-ab12-171da23567f1"
    private data class NodeFields(val provider:Any?, val id:Any?)
    private fun decode(n:Any?=null,g:Any?=null,h:Any?=null)=decodeGrantScope(n,g,h,jsonNull) { raw ->
        (raw as? NodeFields)?.let {
            val provider=it.provider as? String
            val id=it.id as? String
            if(provider!=null&&id!=null)NodeRef(provider,id)else null
        }
    }
    @Test fun malformedNamedNodeNeverBecomesAutomatic() {
        for(v in listOf(3,true,"fixed",listOf("provider","node"),Any())) {
            assertThrows(IllegalArgumentException::class.java){decode(n=v)}
        }
        for(v in listOf(NodeFields(null,"id"),NodeFields(3,"id"),NodeFields("p",true))) {
            assertThrows(IllegalArgumentException::class.java){decode(n=v)}
        }
    }

    @Test fun malformedGroupNeverBecomesAutomatic() {
        for(v in listOf(3,true,listOf(group),Any())) {
            assertThrows(IllegalArgumentException::class.java){decode(g=v)}
        }
    }
    @Test fun explicitNullAndLegacyAbsentRemainAutomatic() {
        for(n in listOf(null,jsonNull))for(g in listOf(null,jsonNull)) {
            assertEquals(DecodedGrantScope(null,null,null),decode(n,g))
        }
    }
    @Test fun validRestrictionsAndConflictsRetainIdentity() {
        assertEquals(group,UUID.fromString(group).toString())
        val fixed=NodeFields("provider","node")
        assertEquals(DecodedGrantScope(NodeRef("provider","node"),null,null),decode(fixed,jsonNull))
        assertEquals(DecodedGrantScope(null,group,null),decode(jsonNull,group))
        assertThrows(IllegalArgumentException::class.java){decode(fixed,group)}
        assertThrows(IllegalArgumentException::class.java){decode(g="bad-id")}
        assertThrows(IllegalArgumentException::class.java){decode(g=group.uppercase())}
    }
    @Test fun malformedHotspotValueNeverBecomesOrdinaryOrCoercedAddress() {
        for(v in listOf(3,true,jsonNull,listOf("192.0.2.1"),Any())) {
            assertThrows(IllegalArgumentException::class.java){decode(h=v)}
        }
        assertEquals(DecodedGrantScope(null,null,"192.0.2.1"),decode(h="192.0.2.1"))
    }
}
