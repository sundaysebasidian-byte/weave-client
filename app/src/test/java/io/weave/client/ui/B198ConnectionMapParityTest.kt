package io.weave.client.ui

import io.weave.client.core.diagnostics.CoreConnection
import kotlin.random.Random
import org.junit.Test

class B198ConnectionMapParityTest {
    private val start="2026-12-26T00:00:00.123456789Z"
    private fun row(id:String,uid:Int,up:Long,down:Long,whenStarted:String=start,measured:Boolean=true)=
        CoreConnection(id,uid,"","tcp","host","Match",emptyList(),up,down,whenStarted,measured)
    private fun checkSample(a: PriorB198ConnectionSpeeds,b:ConnectionSpeeds,rows:List<CoreConnection>,now:Long):List<CoreConnection>{
        val prior=a.sample(rows,now)
        val current=b.sample(rows,now)
        check(prior==current && (prior===rows)==(current===rows))
        for(i in rows.indices){
            check((prior[i]===rows[i])==(current[i]===rows[i]))
            // Speed-only copies continue sharing the already-parsed immutable timestamp.
            if(prior[i]!==rows[i] && rows[i].startedAtInstant!=null)
                check(prior[i].startedAtInstant===rows[i].startedAtInstant && current[i].startedAtInstant===rows[i].startedAtInstant)
        }
        return current
    }
    @Test fun preservesLastDuplicateAndStateAcrossAllSnapshots(){
        val a=PriorB198ConnectionSpeeds()
        val b=ConnectionSpeeds()
        checkSample(a,b,listOf(row("dup",1,1,2),row("dup",1,10,20)),1L)
        val c=checkSample(a,b,listOf(row("dup",1,15,30)),1001L).single()
        check(c.bytesPerSecond==15L) // Last prior duplicate wins; exact 1000 ms.
        val collision=listOf(row("Aa",1,20,30),row("BB",1,30,40),row("Aa",1,25,35))
        checkSample(a,b,collision,2001L)
        val hashed=checkSample(a,b,listOf(row("BB",1,35,45),row("Aa",1,30,40)),3001L)
        check(hashed[0].bytesPerSecond==10L && hashed[1].bytesPerSecond==10L)
        var snapshots=0
        val counters=longArrayOf(Long.MIN_VALUE,-1,0,1,3,10,Long.MAX_VALUE-1,Long.MAX_VALUE)
        val times=longArrayOf(1,2,1001,7002,7003,7003,6000,Long.MAX_VALUE,Long.MIN_VALUE,0)
        for(seed in 0 until 96){
            val old=PriorB198ConnectionSpeeds()
            val newer=ConnectionSpeeds()
            val rng=Random(seed)
            for((k,t) in times.withIndex()){
                val n=listOf(0,1,2,12,48,257,4096)[(seed+k)%7]
                val rows=List(n){i ->
                    val id=when(i%6){0->"Aa";1->"BB";2->"same";else->"id${i % (n/2+1)}"}
                    row(id,if(i%4==0)seed else i%5,counters[(i+k)%counters.size],
                        counters[(3*i+seed+k)%counters.size],
                        listOf(start,"invalid","2026-12-26T00:00:01Z")[rng.nextInt(3)],rng.nextBoolean())
                }
                val input=if(k%2==0)rows else java.util.LinkedList(rows)
                checkSample(old,newer,input,t)
                snapshots++
            }
        }
        check(snapshots==960)
        println("B198-CONNECTION-MAP-PARITY snapshots=$snapshots explicitDuplicatesAndCollisions=2")
    }
}
