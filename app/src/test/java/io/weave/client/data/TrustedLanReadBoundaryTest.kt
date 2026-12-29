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
}
