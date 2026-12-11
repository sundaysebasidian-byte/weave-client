package io.weave.client.transfer

import org.junit.Assert.*
import org.junit.Test

class SubscriptionArchiveTraversalTest {
    private val pass = "offline demo".toCharArray()
    @Test fun knownTypeAndPerEntryCapsAreCheckedBeforeConversion() {
        val zip = BackupCodec.encrypt(mapOf("fixture.json" to "🧶".repeat(4096)), pass, iterations = 100000)
        val external = mutableListOf<String>()
        fun decode(cap:Int, accepts:Boolean) = BackupCodec.decryptEntries(zip,pass,cap,{ accepts }) { _, entry -> external.add(entry) }
        assertThrows(BackupException::class.java) { decode(16384,false) }
        assertThrows(BackupException::class.java) { decode(16383,true) }
        assertTrue(external.isEmpty())
        assertEquals(mapOf("fixture.json" to true),decode(16384,true))
        assertEquals(4096,external.single().codePointCount(0,external.single().length))
    }
    @Test fun mixedProfileNeverReturnsAPartialSubscriptionList() {
        val item = TransferSubscription("数学","local://sample","local contents","00000000-0000-0000-0000-000000000001")
        val selected = SubscriptionFileCodec.encrypt(listOf(item),pass)
        val mixed = BackupCodec.encrypt(BackupCodec.decrypt(selected,pass) + ("z-profile.json" to "{}"),pass,iterations=100000)
        assertThrows(IllegalArgumentException::class.java) { SubscriptionFileCodec.decrypt(mixed,pass) }
        assertEquals(listOf(item),SubscriptionFileCodec.decrypt(selected,pass))
    }
}
