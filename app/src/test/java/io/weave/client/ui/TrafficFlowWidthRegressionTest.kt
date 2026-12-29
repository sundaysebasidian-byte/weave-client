package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import org.junit.Assert.*
import org.junit.Test

class TrafficFlowWidthRegressionTest {
    private fun row(i:Int, uid:Int, exit:String, bytes:Long) =
        CoreConnection("f-$i", uid, "synthetic", "tcp", "192.0.2.1:443", "synthetic", listOf(exit), bytes, 0L,
            "2026-12-29T00:00:00Z", true)
    @Test fun denseBandsAreCenteredWithOrderedFloatSumsAtBothEnds() {
        val rows = listOf(row(0,2,"A",5),row(1,1,"B",19),row(2,2,"B",7),
            row(3,3,"C",13),row(4,1,"A",11),row(5,3,"A",17),row(6,3,"B",23))
        for (input in listOf(rows,rows.reversed(),rows.drop(3)+rows.take(3))) {
            val flow=trafficFlow(input)
            val byKeys=linkedMapOf<Pair<Int,FlowExit>,Long>()
            for (item in input) {
                val key=item.uid to item.flowExit
                byKeys[key]=(byKeys[key]?:0L)+item.uploadBytes
            }
            val total=byKeys.values.sumOf{it.toDouble()}
            val widths=byKeys.mapValues{(_,v)->(2f+(28*(v/total)).toFloat()).coerceAtMost(24f)}
            val left=flow.apps.mapIndexed{i,a -> a to ((i+.5f)*flow.height/flow.apps.size-widths.filterKeys{it.first==a}.values.sum()/2)}.toMap().toMutableMap()
            val right=flow.exits.mapIndexed{i,e -> e to ((i+.5f)*flow.height/flow.exits.size-widths.filterKeys{it.second==e}.values.sum()/2)}.toMap().toMutableMap()
            assertEquals(widths.size,flow.bands.size)
            for (band in flow.bands) {
                val w=widths.getValue(band.app to band.exit)
                val a=left.getValue(band.app);val b=right.getValue(band.exit)
                assertEquals(w.toRawBits(),band.width.toRawBits())
                assertEquals((a+w/2).toRawBits(),band.appY.toRawBits())
                assertEquals((b+w/2).toRawBits(),band.exitY.toRawBits())
                left[band.app]=a+w;right[band.exit]=b+w
            }
        }
    }
    @Test fun emptyAndOneBandRetainExistingCapAndOwnerIdentity() {
        assertTrue(trafficFlow(emptyList()).bands.isEmpty())
        val item=row(0,1,"DIRECT",100)
        val flow=trafficFlow(listOf(item));val band=flow.bands.single()
        assertEquals(14f.toRawBits(),band.width.toRawBits())
        assertEquals(26f.toRawBits(),band.appY.toRawBits())
        assertEquals(26f.toRawBits(),band.exitY.toRawBits())
        assertSame(item,flow.owners[1])
    }
}
