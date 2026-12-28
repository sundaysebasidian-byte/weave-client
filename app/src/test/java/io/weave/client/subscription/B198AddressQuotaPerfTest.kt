package io.weave.client.subscription

import java.net.Inet6Address
import java.net.InetAddress
import java.math.BigDecimal
import java.lang.management.ManagementFactory
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

private object PriorB198Address {
    // Reserved for benchmarking. Only a system DNS answer for an HTTPS name may use it.
    fun isFakeIp(address: InetAddress): Boolean {
        val bytes = address.address
        return bytes.size == 4 && (bytes[0].toInt() and 255) == 198 && bytes[1].toInt() in 18..19
    }

    fun isPublic(address: InetAddress): Boolean {
        val bytes = address.address.map { it.toInt() and 0xff }
        if (bytes.size == 4) return ipv4(bytes)
        if (bytes.size != 16 || (address is Inet6Address && address.scopeId != 0)) return false
        val mapped = bytes.take(10).all { it == 0 } && bytes[10] == 255 && bytes[11] == 255
        val nat64 = bytes.take(12) == listOf(0, 100, 255, 155, 0, 0, 0, 0, 0, 0, 0, 0)
        if (mapped || nat64) return ipv4(bytes.takeLast(4))
        if (bytes[0] and 0xe0 != 0x20) return false
        if (bytes[0] == 0x20 && bytes[1] == 2) return false
        if (bytes[0] == 0x20 && bytes[1] == 1 &&
            (bytes[2] < 2 || (bytes[2] == 0x0d && bytes[3] == 0xb8))) return false
        return !(bytes[0] == 0x3f && bytes[1] == 0xff && bytes[2] and 0xf0 == 0)
    }

    private fun ipv4(b: List<Int>): Boolean = !(b[0] == 0 || b[0] == 10 || b[0] == 127 || b[0] >= 224 ||
        (b[0] == 100 && b[1] in 64..127) || (b[0] == 169 && b[1] == 254) ||
        (b[0] == 172 && b[1] in 16..31) ||
        (b[0] == 192 && (b[1] == 168 || (b[1] == 0 && b[2] in listOf(0, 2)) || (b[1] == 88 && b[2] == 99))) ||
        (b[0] == 198 && (b[1] in 18..19 || (b[1] == 51 && b[2] == 100))) ||
        (b[0] == 203 && b[1] == 0 && b[2] == 113))
}


private object PriorB198Usage {
        private const val MAX_HEADER_LENGTH = 512
        fun parse(
            header: String?, requireCounters: Boolean = false, previousExpiry: Long? = null,
        ): SubscriptionUsage? {
            if (header == null || header.length > MAX_HEADER_LENGTH || header.isBlank()) return null
            var upload = 0L
            var download = 0L
            var total = 0L
            // Quota-only HEAD responses can omit expiry. An explicit zero still removes it.
            var expire: Long? = previousExpiry.takeIf { requireCounters }
            var recognized = false
            val fields = mutableSetOf<String>()
            for (field in header.split(';', ',')) {
                val separator = field.indexOf('=')
                if (separator <= 0) continue
                val key = field.substring(0, separator).trim().lowercase()
                if (key != "upload" && key != "download" && key != "total" && key != "expire") continue
                if (requireCounters && key in fields) return null
                val amount = parseAmount(field.substring(separator + 1))
                if (amount == null) {
                    if (requireCounters) return null
                    continue
                }
                fields.add(key)
                when (key) {
                    "upload" -> upload = amount
                    "download" -> download = amount
                    "total" -> total = amount
                    "expire" -> expire = amount
                }
                recognized = true
            }
            val complete = fields.containsAll(listOf("upload", "download", "total"))
            if (requireCounters && !complete) return null
            return if (recognized) SubscriptionUsage(upload, download, total, expire?.takeIf { it > 0 },
                incompleteCounters = total > 0 && !complete) else null
        }

        private fun parseAmount(raw: String): Long? {
            val value = raw.trim()
            // Provider byte counts are usually unsigned ASCII integers; keep the full decimal fallback.
            if (value.isNotEmpty() && value.all { it in '0'..'9' }) {
                value.toLongOrNull()?.let { return it }
            }
            val decimal = value.toBigDecimalOrNull() ?: return null
            if (decimal.signum() < 0) return null
            if (decimal.signum() == 0) return 0L
            // Bound order of magnitude in O(1) before compareTo/toLong(): ART's BigDecimal.toLong()
            // materializes 10^scale for large negative exponents instead of short-circuiting.
            val integerDigits = decimal.precision().toLong() - decimal.scale().toLong()
            if (integerDigits <= 0L) return 0L
            if (integerDigits > 19L) return Long.MAX_VALUE
            return if (decimal > BigDecimal.valueOf(Long.MAX_VALUE)) Long.MAX_VALUE else decimal.toLong()
        }
}

/** Actual host Kotlin qualification when the locked Android Gradle toolchain is available. */
class B198AddressQuotaPerfTest {
    @Volatile private var sink: Any? = null
    private val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private val gc = ManagementFactory.getGarbageCollectorMXBeans()
    private fun gcCount() = gc.sumOf { it.collectionCount.coerceAtLeast(0) }
    private fun setup() {
        check(bean.isThreadAllocatedMemorySupported); bean.isThreadAllocatedMemoryEnabled = true
        check(bean.isCurrentThreadCpuTimeSupported); bean.isThreadCpuTimeEnabled = true
    }
    private fun sample(action: () -> Any?): LongArray {
        val id=Thread.currentThread().id;val g=gcCount()
        val a=bean.getThreadAllocatedBytes(id);val c=bean.currentThreadCpuTime;val w=System.nanoTime()
        sink=action()
        return longArrayOf(bean.currentThreadCpuTime-c,System.nanoTime()-w,bean.getThreadAllocatedBytes(id)-a,gcCount()-g)
    }
    private fun paired(label: String, old: () -> Any?, next: () -> Any?) {
        assertEquals(old(),next())
        repeat(100) { if(it%2==0){sample(old);sample(next)}else{sample(next);sample(old)} }
        repeat(40) { i ->
            val a:LongArray;val b:LongArray
            if(i%2==0){a=sample(old);b=sample(next)}else{b=sample(next);a=sample(old)}
            println("B198-P1P3-RAW label=$label i=$i old=${a.joinToString(",")} new=${b.joinToString(",")}")
        }
        assertEquals(old(),next())
    }
    private fun sampleAddresses(n:Int): List<InetAddress> = List(n){i ->
        if(i%2==0)InetAddress.getByAddress(byteArrayOf(8,8,4,i.toByte()))
        else Inet6Address.getByAddress(null,byteArrayOf(0x26,0x06,0x47,0,0,0,0,0,0,0,0,0,0,0,0,(i+1).toByte()),0)
    }
    @Test fun actualAddressPredicateRetainsPolicyAndReducesWork() {
        setup()
        val rng=Random(198)
        val mixed=List(8200){i ->
            val bytes=ByteArray(if(i%3==0)4 else 16);rng.nextBytes(bytes)
            if(bytes.size==16 && i%5==0){bytes.fill(0,0,12);bytes[10]=(-1).toByte();bytes[11]=(-1).toByte()}
            if(bytes.size==16 && i%7==0){bytes.fill(0,0,12);bytes[1]=100;bytes[2]=(-1).toByte();bytes[3]=0x9b.toByte()}
            if(bytes.size==4)InetAddress.getByAddress(bytes) else Inet6Address.getByAddress(null,bytes,if(i%17==0)3 else 0)
        }
        for(address in mixed) {
            assertEquals(PriorB198Address.isPublic(address),PublicSubscriptionAddress.isPublic(address))
            assertEquals(PriorB198Address.isFakeIp(address),PublicSubscriptionAddress.isFakeIp(address))
        }
        // Local raw literal addresses only; no DNS, socket or external request.
        for(n in listOf(1,2,4,32,8200)){
            val rows=if(n==8200)mixed else sampleAddresses(n)
            val repeats=if(n==8200)5 else 4096/n
            fun work(prior:Boolean):Int {
                var accepted=0
                repeat(repeats){for(address in rows)
                    if(if(prior)PriorB198Address.isPublic(address) else PublicSubscriptionAddress.isPublic(address)) accepted++}
                return accepted
            }
            paired("address-$n",{work(true)},{work(false)})
        }
    }
    private data class Header(val text:String?,val strict:Boolean,val expiry:Long?)
    @Test fun actualQuotaParserPreservesEveryFieldAndUsesFewerSets() {
        setup()
        val normal=List(256){i->Header("upload=${i+1};download=${i+2};total=${i+100};expire=${i+900}",i%2==0,90)}
        val mixedText=listOf(null,"","unknown=bad","upload=1","upload=2;total=7;download=bad",
            "upload=1;download=2;total=3;UPLOAD=9", "upload=1;download=2;total=3;expire=0",
            "upload=1e5;download=.2;total=9223372036854775808", "upload=-1;download=2;total=3",
            " upload=1 , download=2, total=3 , EXPIRE=1e-3","a".repeat(513),
            "upload=9223372036854775807;download=2;total=3","expire=broken;total=0","expire=2;expire=0",
            "upload=0;download=0;total=0")
        val mixed=buildList {for(text in mixedText)for(strict in listOf(false,true))for(expiry in listOf(null,0L,90L,Long.MAX_VALUE))add(Header(text,strict,expiry))}
        val rng=Random(198)
        val fields=listOf("upload","download","total","expire","UPLOAD","unknown","")
        val amounts=listOf("0","1","-1","bogus","1.2","1e4","1e-4","9223372036854775807","9223372036854775808","+3"," ")
        repeat(16384){
            val text=List(rng.nextInt(0,10)){"${fields[rng.nextInt(fields.size)]}=${amounts[rng.nextInt(amounts.size)]}"}.joinToString(if(it%2==0)";" else ",")
            val strict=it%3==0;val expiry=if(it%5==0)null else it.toLong()
            assertEquals(PriorB198Usage.parse(text,strict,expiry),SubscriptionUsage.parse(text,strict,expiry))
        }
        fun work(rows:List<Header>, repeats:Int, prior:Boolean):List<SubscriptionUsage?> {
            var result=emptyList<SubscriptionUsage?>()
            repeat(repeats){result=rows.map{if(prior)PriorB198Usage.parse(it.text,it.strict,it.expiry) else SubscriptionUsage.parse(it.text,it.strict,it.expiry)}}
            return result
        }
        for(n in listOf(1,16,256)){
            val rows=normal.take(n);val repeats=4096/n
            paired("quota-normal-$n",{work(rows,repeats,true)},{work(rows,repeats,false)})
        }
        paired("quota-mixed",{work(mixed,36,true)},{work(mixed,36,false)})
        for(h in mixed)assertEquals(PriorB198Usage.parse(h.text,h.strict,h.expiry),SubscriptionUsage.parse(h.text,h.strict,h.expiry))
    }
}
