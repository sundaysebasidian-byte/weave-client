package io.weave.client.data

import android.content.SharedPreferences
import android.net.wifi.WifiInfo
import io.weave.client.core.vpn.TrustedWifiId
import java.lang.reflect.Proxy
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class TrustedLanReadBoundaryTest {
    private val restricted=TrustedLanPolicy(true)
    private fun fixture(value:Any?):SharedPreferences {
        val type=SharedPreferences::class.java
        return Proxy.newProxyInstance(type.classLoader,arrayOf(type)){_,method,args->
            when(method.name){ "getString" -> if(args[0]=="trusted_wifi")value else error("unexpected key")
                else -> error("unexpected preference method")
            }
        }as SharedPreferences
    }
    @Test fun wrongTypedStoredTrustCannotAbortEntireProfileOrOpenLan() {
        val prefs=fixture(100)
        val result=resolveTrustedLanPolicy({prefs.getString("trusted_wifi",null)}){error("invalid ciphertext not decoded")}
        assertEquals(restricted,result)
    }
    @Test fun failedIndependentTrustPreferenceAccessDefaultsRestricted() {
        val result=resolveTrustedLanPolicy({throw IllegalStateException("fixture unreadable trust preference")}){error("no record")}
        assertEquals(restricted,result)
    }
    @Test fun onlyConfirmedMissingPinIsUnrestrictedAndNotDecoded() {
        val prefs=fixture(null)
        assertEquals(TrustedLanPolicy(false),resolveTrustedLanPolicy({prefs.getString("trusted_wifi",null)}){error("absent")})
    }
    @Test fun knownAuthenticatedWifiAndHotspotPolicyDecodeUnchanged() {
        val wifi=TrustedWifiId.from("fixture","12:34:56:78:9a:bc",WifiInfo.SECURITY_TYPE_PSK)!!
        val prefs=fixture("cipher")
        assertEquals(TrustedLanPolicy(true,wifi),resolveTrustedLanPolicy({prefs.getString("trusted_wifi",null)}){cipher->
            assertEquals("cipher",cipher);TrustedLanPolicy(true,wifi)
        })
        assertEquals(TrustedLanPolicy(true,hotspotOnly=true),resolveTrustedLanPolicy({"cipher"}){TrustedLanPolicy(true,hotspotOnly=true)})
    }
    @Test fun decodeFailureUnknownWifiOrStaleEpochStayRestricted() {
        assertEquals(restricted,resolveTrustedLanPolicy({"cipher"}){throw SecurityException("fixture decode")})
        val unknown=TrustedWifiId.from("fixture","00:00:00:00:00:00",WifiInfo.SECURITY_TYPE_PSK)
        assertNull(unknown)
        assertEquals(restricted,resolveTrustedLanPolicy({"cipher"}){TrustedLanPolicy(true,unknown)})
        assertEquals(restricted,resolveTrustedLanPolicy({"cipher"}){restricted})
    }
    @Test fun readCancellationAndFatalErrorsAreNotSwallowed() {
        val cancel=CancellationException("fixture")
        assertSame(cancel,assertThrows(CancellationException::class.java){resolveTrustedLanPolicy({throw cancel}){restricted}})
        val fatal=AssertionError("fixture")
        assertSame(fatal,assertThrows(AssertionError::class.java){resolveTrustedLanPolicy({throw fatal}){restricted}})
    }

    @Test fun malformedAuthenticatedPinCannotAuthorizeWifiOrHotspot() {
        val epoch = "fixture-epoch"
        val good = mapOf("epoch" to epoch, "ssid" to "FixtureWiFi", "bssid" to "02:00:00:00:00:42", "security" to 2)
        val id = requireNotNull(TrustedWifiId.from("FixtureWiFi", "02:00:00:00:00:42", 2))
        assertEquals(TrustedLanPolicy(true, id), decodeTrustedLanPin(good, epoch, true))
        assertEquals(TrustedLanPolicy(true, id), decodeTrustedLanPin(good, epoch, false))
        val hp = mapOf("epoch" to epoch, "scope" to "hotspot")
        assertEquals(TrustedLanPolicy(true, hotspotOnly = true), decodeTrustedLanPin(hp, epoch, true))
        assertEquals(restricted, decodeTrustedLanPin(hp, epoch, false))
        for (bad in listOf(good + ("scope" to "other"), good + ("scope" to "hotspot"),
            good + ("security" to "2"), good + ("security" to 2.0), good + ("ssid" to 123),
            good + ("epoch" to 1), good - "bssid", hp + ("ssid" to "FixtureWiFi"))) {
            assertEquals(bad.toString(), restricted, decodeTrustedLanPin(bad, epoch, true))
        }
    }

    @Test fun decoderCancellationAndFatalFailureMustNotBecomeOrdinaryRestrictedValue() {
        val cancelled = CancellationException("fixture")
        assertSame(cancelled, assertThrows(CancellationException::class.java) {
            resolveTrustedLanPolicy({ "cipher" }) { throw cancelled }
        })
        val fatal = AssertionError("fixture")
        assertSame(fatal, assertThrows(AssertionError::class.java) {
            resolveTrustedLanPolicy({ "cipher" }) { throw fatal }
        })
        assertEquals(restricted, resolveTrustedLanPolicy({ "cipher" }) { error("ordinary invalid payload") })
    }
}
