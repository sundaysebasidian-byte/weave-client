package io.weave.client.subscription.convert

import kotlin.random.Random
import java.math.BigDecimal
import java.math.BigInteger
import org.junit.Assert.*
import org.junit.Test

class FieldStringListsTest {
    private fun expected(fields: Fields, keys: Array<out String>): List<String> {
        for (key in keys) {
            val value = fields[key]
            val rows = if (value is List<*>) {
                value.filter { it is String || it is Number }.map { it.toString().trim() }
            } else {
                val text = when(value) {
                    is String -> value.takeIf { it.isNotBlank() }
                    is Int, is Long, is Boolean -> value.toString()
                    is Double -> if (value == Math.rint(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()
                    else -> null
                }
                text?.split(',')?.map(String::trim).orEmpty()
            }
            val result=rows.filter { it.isNotEmpty() }
            if(result.isNotEmpty()) return result
        }
        return emptyList()
    }
    @Test fun typesPrecedenceOrderDuplicatesAndTrim() {
        val fields= mapOf("primary" to listOf(null,true, false, "\u00a0", "  h2\t", 1, 1L, 2.0, Float.NaN, BigDecimal("1.50"), BigInteger("12345678901234567890"), listOf("ignored"), mapOf("ignored" to 1), " h2 ", "a,b"),
            "fallback" to "late")
        assertEquals(listOf("h2","1","1","2.0","NaN","1.50","12345678901234567890","h2","a,b"),fields.strings("primary","fallback"))
        assertEquals(listOf("a","b","a"),mapOf("primary" to listOf(null,true," ","\u2003"), "fallback" to " , a ,\u2003b\u00a0, a,,").strings("primary","fallback"))
        assertEquals(listOf("false"),mapOf("primary" to false).strings("primary"))
        assertEquals(listOf("2"),mapOf("primary" to 2.0).strings("primary"))
        assertTrue(emptyMap<String,Any?>().strings("missing").isEmpty())
        assertTrue(fields.strings().isEmpty())
    }
    @Test fun allUtf16UnitsAndCommaBoundaries() {
        val all=List(65536){it.toChar().toString()}
        val f=mapOf("a" to all)
        assertEquals(all.filter { it.trim().isNotEmpty() }.map(String::trim),f.strings("a"))
        for(r in listOf("",",",",,,"," \u00a0 , \n\r ,",",a,",",a,,b","\uD800,\uDC00,🌧",",\u0000,a,\u2007,\u202F,")) {
            val fields=mapOf("x" to r,"y" to "backup")
            assertEquals(expected(fields,arrayOf("x","y")),fields.strings("x","y"))
        }
    }
    @Test fun generatedMixedValuesAndFallbackParity() {
        val random=Random(202)
        val v:List<Any?> = listOf(null,"",",",",a,b,,a,","\n\t","\u00a0 a \u2003",0,1L,2.0,-0.0,Double.NaN,Double.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,true, false,Byte.MAX_VALUE,Short.MIN_VALUE,BigDecimal("1.25"),listOf("a"),mapOf("a" to "b"),"\uD800","\uDC00","🌧")
        repeat(6000) {
            fun randomValue():Any?= if(random.nextBoolean()) List(random.nextInt(0,16)){v.random(random)} else v.random(random)
            val fields=mapOf("a" to randomValue(),"b" to randomValue(),"c" to randomValue())
            val keys=arrayOf("missing","a","b","b","c")
            assertEquals(expected(fields,keys), fields.strings(*keys))
        }
    }
}
