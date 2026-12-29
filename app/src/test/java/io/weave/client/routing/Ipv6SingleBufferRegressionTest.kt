package io.weave.client.routing

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class Ipv6SingleBufferRegressionTest {
    private fun bytes(groups:List<Int>):ByteArray=ByteArray(16){i->if(i%2==0)(groups[i/2] ushr 8).toByte() else groups[i/2].toByte()}
    private fun mask(prefix:Int)=ByteArray(16){i->
        val rem=prefix-i*8
        when {rem>=8->(-1).toByte(); rem<=0->0;else->(0xff shl (8-rem)).toByte()}
    }
    private fun checkLiteral(literal:String, expected:ByteArray) {
        assertArrayEquals(expected,LocalRouteRuleValidator.parseIpv6Address(literal){error("numeric parser must not invoke DNS")})
        for(p in listOf(0,1,7,8,15,16,31,32,63,64,65,95,96,97,127,128)) {
            val c=LocalRouteRuleValidator.parseIpv6Cidr("$literal/$p")!!
            val m=mask(p)
            assertArrayEquals(m,c.mask)
            assertArrayEquals(ByteArray(16){(expected[it].toInt() and m[it].toInt()).toByte()},c.network)
        }
    }
    @Test fun everyCompressedLeftRightWidthAndOverlapUsesExactBytes() {
        for(l in 0..7)for(r in 0..(7-l)) {
            val left=List(l){0x100+it*71}
            val right=List(r){0xabc-it*23}
            val literal=left.joinToString(":"){it.toString(16)}+"::"+right.joinToString(":"){it.toString(16)}
            checkLiteral(literal,bytes(left+List(8-l-r){0}+right))
        }
        checkLiteral("1:00FF:7f:abcd:0:2:3:FFFF",bytes(listOf(1,255,127,0xabcd,0,2,3,65535)))
    }
    @Test fun embeddedIpv4TailEveryAllowedLeftRightPositionAndInvalidBoundary() {
        for(l in 0..5)for(r in 0..(5-l)) {
            val left=List(l){0xab0+it};val right=List(r){0xcd0+it}
            val literal=left.joinToString(":"){it.toString(16)}+"::"+(right.map{it.toString(16)}+"192.0.2.128").joinToString(":")
            checkLiteral(literal,bytes(left+List(6-l-r){0}+right+listOf(0xc000,0x0280)))
        }
        checkLiteral("1:2:3:4:5:6:192.0.2.128",bytes(listOf(1,2,3,4,5,6,0xc000,0x0280)))
        for(s in listOf("1:2:3:4:5:6::192.0.2.128","1:2:3:4:5:6:7::8","::1:2:3:4:5:6:7:8","1::2::3",":1::2","1::2:",":::","::ffff:192.0.2.256","::ffff:192.00.2.128","::ffff:192.0.2.128:1","1:2:192.0.2.1::","[::1]","fe80::1%eth0","10000::","::ffff:١٩٢.0.2.1")) {
            assertNull(s,LocalRouteRuleValidator.parseIpv6Address(s){error("invalid numeric input must not invoke DNS")})
            assertNull(s,LocalRouteRuleValidator.parseIpv6Cidr("$s/64"))
        }
    }
    @Test fun numericPrefixesAreExactAndOutputArraysOwned() {
        for(prefix in listOf("","-0","+1","001","064","١","129","/64","1/2"," 64","64 ","2147483647"))assertNull(prefix,LocalRouteRuleValidator.parseIpv6Cidr("2001:db8::1/$prefix"))
        val a=LocalRouteRuleValidator.parseIpv6Address("2001:db8::1")!!
        val b=LocalRouteRuleValidator.parseIpv6Address("2001:db8::1")!!
        assertNotSame(a,b);a[0]=0;assertEquals(0x20.toByte(),b[0])
        val v=LocalRouteRuleValidator.parseIpv6Cidr("2001:db8::1/64")!!
        assertNotSame(v.network,v.mask)
    }
}
