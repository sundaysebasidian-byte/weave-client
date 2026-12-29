package io.weave.client.subscription
import org.junit.Assert.*
import org.junit.Test

class JsonCommentDepthBoundaryTest {
    @Test fun relaxedLineCommentsEndAtEitherCarriageReturnOrLineFeed() {
        for(eol in listOf("\r", "\n", "\r\n")) {
            val json="// before" + eol + "{\"a\":1,// between" + eol + "\"b\":[2,// list" + eol + "3,],}"
            assertEquals(mapOf("a" to 1L,"b" to listOf(2L,3L)),BoundedJsonReader.parseDocument(json))
        }
    }

    @Test fun strictReaderStillRejectsCommentsWhileRelaxedRetainsTextAndBlockRules() {
        for(eol in listOf("\r","\n","\r\n")) {
            val json="{\"a\":1,// not strict"+eol+"\"b\":2}"
            assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseObject(json)}
        }
        val json="{/* first\rnext */\"text\":\"a // b\\rnext\",\"number\":1} // eof"
        assertEquals(mapOf("text" to "a // b\rnext","number" to 1L),BoundedJsonReader.parseDocument(json))
        assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseDocument("{\"a\":1,/* unfinished")}
    }

    private fun wrapped(depth:Int,terminal:String,array:Boolean):String {
        var text=terminal
        repeat(depth){ text=if(array) "[$text]" else "{\"value\":$text}"}
        return text
    }

    @Test fun strictEmptyObjectAtNextDepthCannotBypassTheBound() {
        val accepted=wrapped(40,"{}",false)
        assertNotNull(BoundedJsonReader.parseObject(accepted))
        assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseObject(wrapped(41,"{}",false))}
        assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseObject(wrapped(41,"{\"x\":1}",false))}
        assertNotNull(BoundedJsonReader.parseObject(wrapped(40,"{\"x\":1}",false)))
    }

    @Test fun relaxedEmptyArrayAtNextDepthCannotBypassTheBound() {
        assertNotNull(BoundedJsonReader.parseDocument(wrapped(40,"[]",true)))
        assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseDocument(wrapped(41,"[]",true))}
        assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseDocument(wrapped(41,"[1]",true))}
        assertNotNull(BoundedJsonReader.parseDocument(wrapped(40,"[1]",true)))
    }

    @Test fun mixedObjectArrayHasSameEntryBoundAndExistingLimits() {
        fun mix(depth:Int):String {
            var text="[]"
            repeat(depth){i->text=if(i%2==0) "{\"v\":$text}" else "[$text]"}
            return text
        }
        assertNotNull(BoundedJsonReader.parseDocument(mix(40)))
        assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseDocument(mix(41))}
        assertThrows(SubscriptionImportException::class.java){BoundedJsonReader.parseObject("{\"x\":1,\"x\":2}")}
    }
}
