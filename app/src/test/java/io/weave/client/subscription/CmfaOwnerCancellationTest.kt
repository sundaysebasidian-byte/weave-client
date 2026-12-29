package io.weave.client.subscription

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class CmfaOwnerCancellationTest {
    private val a="/11111111-1111-1111-1111-111111111111"
    private val b="/22222222-2222-2222-2222-222222222222"
    private val dir="vnd.android.document/directory"
    private val payload="proxy-providers:\n  first: {type: file, path: providers/one.yaml}\n  second: {type: file, path: providers/two.yaml}\n"
    private val node="proxies: [{name: fixture, type: socks5, server: example.test, port: 1080}]"
    private fun children(id:String)=if(id=="/")listOf(CmfaDocument(a,"A",dir),CmfaDocument(b,"B",dir))else listOf(CmfaDocument("$id/config.yaml","config.yaml","text/yaml"))
    @Test fun catalogueCancellationStopsLaterMetadataAndDoesNotSwallowProviderCancellation(){
        val marker=CancellationException("fixture");var cancelled=false;val calls=mutableListOf<String>()
        fun check(){if(cancelled)throw marker}
        val root=CmfaDocument("/","root",dir)
        assertSame(marker,assertThrows(CancellationException::class.java){
            CmfaProfileCatalogue.recordsOwned("/",root,{id->calls+=id;children(id).also{if(id==a)cancelled=true}},::check,{_,_->error("no read")})
        })
        assertEquals(listOf("/",a),calls)
        calls.clear();cancelled=false
        assertSame(marker,assertThrows(CancellationException::class.java){
            CmfaProfileCatalogue.recordsOwned("/",root,{id->calls+=id;if(id==a)throw marker;children(id)},::check,{_,_->error("no read")})
        })
        assertEquals(listOf("/",a),calls)
    }
    @Test fun selectedReadBelongsToNewOwnerAndStopsBeforeNextProvider(){
        var catalogueCancelled=false;var readCancelled=false;val marker=CancellationException("fixture read");val calls=mutableListOf<String>()
        fun catalogueCheck(){check(!catalogueCancelled)}
        fun readCheck(){if(readCancelled)throw marker}
        val rows=CmfaProfileCatalogue.recordsOwned("/",CmfaDocument("/","root",dir),::children,::catalogueCheck,{id,checkActive->
            checkActive();calls+=id
            if(id.endsWith("one.yaml")){readCancelled=true;checkActive()}
            if(id.endsWith("config.yaml"))payload else node
        })
        catalogueCancelled=true // The selection is independent; do not retain catalogue's old ownership check.
        assertSame(marker,assertThrows(CancellationException::class.java){rows.first().readOwned(::readCheck)})
        assertEquals(listOf("$a/config.yaml","$a/providers/one.yaml"),calls)
    }
    @Test fun nonCmfaRecordStillChecksCurrentOwnerBeforeAndAfterItsRead(){
        var done=false;var read=0;val marker=CancellationException("fixture")
        val record=ClientSourceRecord(ClientSourceEntry("id","fixture"),"local://fixture"){read++;done=true;node}
        fun check(){if(done)throw marker}
        assertSame(marker,assertThrows(CancellationException::class.java){record.readOwned(::check)})
        assertEquals(1,read)
        assertSame(marker,assertThrows(CancellationException::class.java){record.readOwned(::check)})
        assertEquals(1,read)
        assertEquals(node,record.read())
    }
}
