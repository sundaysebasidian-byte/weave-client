package io.weave.client.apps

import org.junit.Assert.*
import org.junit.Test

class NewAppReminderWatermarkTest {
    private val first=AppInstall("fixture.first",101,false,true)
    private val second=AppInstall("fixture.second",102,false,true)
    private val rows=listOf(first,second)
    private class Fake {
        var enabled=true;var importance:Int?=3;var watermark=100L
        val active=linkedSetOf<String>();val posted=mutableListOf<String>()
        fun ready()=newAppReminderCanPost({enabled},{importance})
        fun post(row:AppInstall){posted+=row.name;active+=row.name}
        fun advance(){watermark=200}
    }
    @Test fun unknownOrBlockedChannelDoesNotConsumeWindow(){
        for(value in listOf(null,0,-1000)){
            val f=Fake();f.importance=value
            assertFalse(f.ready())
            completeNewAppReminderScan(rows,f::ready,f::post,f::advance)
            assertEquals(100L,f.watermark);assertTrue(f.posted.isEmpty())
        }
    }
    @Test fun permissionOrChannelLostDuringCatalogueWorkKeepsWindowAndSkipsPosting(){
        for(mode in listOf("permission","channel")){
            val f=Fake();assertTrue(f.ready())
            // The foreground scanner may have loaded labels for several packages in between.
            if(mode=="permission")f.enabled=false else f.importance=0
            completeNewAppReminderScan(rows,f::ready,f::post,f::advance)
            assertEquals(100L,f.watermark);assertTrue(f.posted.isEmpty())
        }
    }
    @Test fun lossAfterFirstPostDoesNotDiscardSecondAndStableRetryUsesSameTags(){
        val f=Fake()
        completeNewAppReminderScan(rows,f::ready,{row->f.post(row);f.enabled=false},f::advance)
        assertEquals(100L,f.watermark);assertEquals(listOf(first.name),f.posted)
        f.enabled=true
        completeNewAppReminderScan(rows,f::ready,f::post,f::advance)
        assertEquals(200L,f.watermark);assertEquals(setOf(first.name,second.name),f.active)
        assertEquals(listOf(first.name,first.name,second.name),f.posted)
    }
    @Test fun lossImmediatelyAfterLastPostAndManagerRejectionCannotAdvance(){
        val f=Fake()
        completeNewAppReminderScan(rows,f::ready,{row->f.post(row);if(row==second)f.importance=0},f::advance)
        assertEquals(100L,f.watermark)
        f.importance=3
        completeNewAppReminderScan(rows,f::ready,{throw SecurityException("fixture manager denies")},f::advance)
        assertEquals(100L,f.watermark)
        assertFalse(newAppReminderCanPost({throw SecurityException("fixture")},{3}))
        assertFalse(newAppReminderCanPost({true},{throw SecurityException("fixture")}))
    }
    @Test fun activeFullAndEmptyScanAdvancesExactlyOnceWithoutChangingEligibility(){
        for(items in listOf(rows,emptyList())){
            val f=Fake();var advanceCalls=0
            completeNewAppReminderScan(items,f::ready,f::post,{advanceCalls++;f.advance()})
            assertEquals(1,advanceCalls);assertEquals(200L,f.watermark)
            assertEquals(items.map{it.name},f.posted)
        }
    }
}
