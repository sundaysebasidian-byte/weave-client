package io.weave.client.policy

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PolicyModuleImportIntegrationTest {
    private val rule = PolicyRule(PolicyRuleType.DOMAIN, "fixture.invalid", PolicyRuleAction.REJECT)
    private fun module(version: Int) = PolicyPack("test-module", "Fixture", version, "", "local", listOf(rule),
        "", PolicyPackIntegrity.UNSIGNED_REVIEW)
    @Test fun onlyStrictTypedDeclarativeDataPasses() {
        val raw = PolicyPackCodec.encode(module(1))
        assertEquals(1, PolicyPackCodec.decode(raw).rules.size)
        for (bad in listOf(raw + "x", raw.replaceFirst("{","{\"version\":2,"),
            JSONObject(raw).put("version", "1").toString(), JSONObject(raw).put("signature", "none").toString(),
            JSONObject(raw).put("other", "fixture").toString(), JSONObject(raw).also {
                it.getJSONArray("rules").getJSONObject(0).put("unexpected", false)
            }.toString())) {
            assertThrows(IllegalArgumentException::class.java) { PolicyPackCodec.decode(bad) }
        }
    }
    @Test fun previewCannotWriteOrReplaceANewerInstalledModule() {
        withStore { store ->
            val initial = store.previewImport(decodedUnsigned(1))
            assertTrue(store.list().isEmpty())
            assertFalse(store.applyImport(initial).active)
            store.setActive("test-module", true)
            val stale = store.previewImport(decodedUnsigned(2))
            assertTrue(store.read("test-module").active)
            store.applyImport(store.previewImport(decodedUnsigned(3)))
            assertThrows(IllegalStateException::class.java) { store.applyImport(stale) }
            assertThrows(IllegalArgumentException::class.java) { store.previewImport(decodedUnsigned(2)) }
            assertEquals(3, store.read("test-module").version)
            assertFalse(store.read("test-module").active)
            store.delete("test-module")
            assertTrue(store.list().isEmpty())
        }
    }

    private fun withStore(run: (PolicyPackStore) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(base.cacheDir.toPath(), "weave-module").toFile()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = dir
            override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo(base.applicationInfo).apply { dataDir = dir.absolutePath }
        }
        try { run(PolicyPackStore(context)) } finally { dir.deleteRecursively() }
    }

    @Test fun higherVersionNeedsSameSigningKeyAndSignedRestoreCannotRollBack() {
        withStore { store ->
            val v1 = signed(1)
            val invalid = v1.copy(signatureValue = "A" + checkNotNull(v1.signatureValue).drop(1))
            val wrongPayload = v1.copy(name = "Different fixture")
            for (pack in listOf(invalid, wrongPayload)) {
                assertThrows(PolicyPackException::class.java) { PolicyPackCodec.decode(PolicyPackCodec.encode(pack)) }
            }
            val first = store.previewImport(v1)
            assertNull(first.previous)
            assertNotNull(first.signerFingerprint)
            store.applyImport(first)
            store.setActive(v1.id, true)

            assertThrows(IllegalArgumentException::class.java) { store.previewImport(signed(2, alternateSigner = true)) }
            assertThrows(IllegalArgumentException::class.java) { store.previewImport(decodedUnsigned(2)) }
            val second = store.previewImport(signed(2))
            assertTrue(second.replacesActiveVersion)
            assertFalse(store.applyImport(second).active)
            assertThrows(IllegalArgumentException::class.java) { store.restore(v1.copy(active = true)) }
            assertThrows(IllegalArgumentException::class.java) { store.restore(signed(3, alternateSigner = true)) }
            assertTrue(store.restore(signed(2).copy(active = true)).active)
            assertEquals(2, store.read(v1.id).version)
        }
    }

    private fun decodedUnsigned(version: Int): PolicyPack = PolicyPackCodec.decode(PolicyPackCodec.encode(module(version)))

    // Public Ed25519 vectors for Android's canonical JSON: JSONStringer escapes the
    // slash in weave-policy/v1. Test the real verifier and store without generating
    // a key through AndroidKeyStore.
    private fun signed(version: Int, alternateSigner: Boolean = false): PolicyPack {
        val publicKey = if (alternateSigner)
            "MCowBQYDK2VwAyEAgz911OmrIafewA4v+cOCF40XvtCipHAlObFpwuxU3JM="
        else "MCowBQYDK2VwAyEA8eSDvSLtLfjXFYd5sa15hZKAEyvv732wP4qwd0eP+RA="
        val signature = when (version to alternateSigner) {
            (1 to false) -> "+BYpE0Qcm50l0pooE3fBA3Ghzo5chpW6KlWoHJYCkSF5qwuToQq7JC47bks0nxKtM0PxS58cTodtM8Ap/rrRCQ=="
            (2 to false) -> "uduv4bWcTzzqmfXk3PYz3TA6GQVIYVIeTaWFTRO0akJL2//7In57gVjGJJWNoIbySgUyobu9/Aqf7QA8cbO2Dw=="
            (2 to true) -> "iaGGWU1lgWu9vJ1DoF4mHhSvNuWF9qZgvd/kaGSdTRju5KA5LLodZj1DoZpm0U1r0Va4dsRrE2J/fUG8O7dECQ=="
            (3 to true) -> "14nLpKrFVsZMDq/19o8Vq7k8ZiNJ4bxF/AuUREKc/toZ1SGJf6KlSy5GgCGQZLpi5XDkZgV1FCbupBcA1aDLCg=="
            else -> error("Missing fixture for version and signer")
        }
        val pack = module(version).copy(signatureAlgorithm = "Ed25519", signaturePublicKey = publicKey,
            signatureValue = signature)
        return PolicyPackCodec.decode(PolicyPackCodec.encode(pack))
    }
}
