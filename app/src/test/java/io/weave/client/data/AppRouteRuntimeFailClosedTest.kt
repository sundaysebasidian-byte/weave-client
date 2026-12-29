package io.weave.client.data

import android.content.SharedPreferences
import io.weave.client.domain.RouteKind
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class AppRouteRuntimeFailClosedTest {
    private fun fixture(packages: Any, values: Map<String, Any?>): SharedPreferences {
        val type=SharedPreferences::class.java
        return Proxy.newProxyInstance(type.classLoader,arrayOf(type)) { _,method,args ->
            when(method.name) {
                "getStringSet" -> packages
                "getString","getLong" -> values[args[0] as String] ?: args[1]
                else -> error("unexpected preferences method")
            }
        } as SharedPreferences
    }
    private val valid=mapOf("route.fixture.alpha.kind" to "DIRECT","route.fixture.alpha.name" to "Alpha")
    @Test fun malformedDeclaredValidPackagesStayProtectedInsteadOfFallingToDefault() {
        val prefs=fixture(linkedSetOf("fixture.alpha","fixture.missing","fixture.unknown","fixture.noname"),
            valid+mapOf("route.fixture.missing.kind" to "FIXED","route.fixture.unknown.kind" to "BAD",
            "route.fixture.noname.kind" to "BLOCK"))
        var reads=0
        val routes=AppRouteStore.readForRouting { reads++;prefs }
        assertEquals(1,reads)
        assertEquals(setOf("fixture.alpha","fixture.missing","fixture.unknown","fixture.noname"),routes.map{it.packageName}.toSet())
        assertEquals(RouteKind.DIRECT,routes.single{it.packageName=="fixture.alpha"}.target.kind)
        for(row in routes.filter{it.packageName!="fixture.alpha"}) {
            assertEquals(RouteKind.BLOCK,row.target.kind);assertEquals(row.packageName,row.appName)
            assertNull(row.target.subscriptionId);assertNull(row.target.nodeId);assertNull(row.target.groupId)
        }
    }
    @Test fun typeCorruptionOfOneRecordBlocksOnlyThatDeclaredApp() {
        val prefs=fixture(setOf("fixture.alpha","fixture.wrong"),valid+mapOf("route.fixture.wrong.kind" to 123))
        val routes=AppRouteStore.readForRouting { prefs }
        assertEquals(RouteKind.DIRECT,routes.single{it.packageName=="fixture.alpha"}.target.kind)
        assertEquals(RouteKind.BLOCK,routes.single{it.packageName=="fixture.wrong"}.target.kind)
        // UI/non-strict and backup strict retain their original behavior for bad typed storage.
        assertThrows(ClassCastException::class.java){AppRouteStore.readAll({prefs})}
        assertThrows(ClassCastException::class.java){AppRouteStore.readAll({prefs},strict=true)}
    }
    @Test fun malformedPackageIdentityOrOuterStorageFailureCannotInventAnOwner() {
        assertThrows(IllegalStateException::class.java){AppRouteStore.readForRouting { fixture(setOf("notpackage"), emptyMap()) }}
        assertThrows(ClassCastException::class.java){AppRouteStore.readForRouting { fixture("not-a-set",emptyMap()) }}
        val failure=IllegalStateException("outer storage")
        val result=runCatching { AppRouteStore.readForRouting { throw failure } }.exceptionOrNull()
        assertSame(failure,result)
    }
    @Test fun uiFilteringAndStrictBackupRemainUnchangedAndValidRuntimeRoutesAreExact() {
        val malformed=fixture(setOf("fixture.alpha","fixture.missing"),valid)
        assertEquals(listOf("fixture.alpha"),AppRouteStore.readAll({malformed}).map{it.packageName})
        assertThrows(IllegalStateException::class.java){AppRouteStore.readAll({malformed},strict=true)}
        val values=valid+mapOf("route.fixture.zulu.kind" to "FIXED","route.fixture.zulu.name" to "Zulu",
            "route.fixture.zulu.subscription" to "sub","route.fixture.zulu.node" to "node")
        val prefs=fixture(linkedSetOf("fixture.zulu","fixture.alpha"),values)
        assertEquals(AppRouteStore.readAll({prefs},strict=true),AppRouteStore.readForRouting { prefs })
    }
}
