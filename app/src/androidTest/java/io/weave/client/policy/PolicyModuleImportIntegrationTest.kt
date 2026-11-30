package io.weave.client.policy

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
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
            val key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            val otherKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            val v1 = signed(1, key)
            val first = store.previewImport(v1)
            assertNull(first.previous)
            assertNotNull(first.signerFingerprint)
            store.applyImport(first)
            store.setActive(v1.id, true)

            assertThrows(IllegalArgumentException::class.java) { store.previewImport(signed(2, otherKey)) }
            assertThrows(IllegalArgumentException::class.java) { store.previewImport(decodedUnsigned(2)) }
            val second = store.previewImport(signed(2, key))
            assertTrue(second.replacesActiveVersion)
            assertFalse(store.applyImport(second).active)
            assertThrows(IllegalArgumentException::class.java) { store.restore(v1.copy(active = true)) }
            assertThrows(IllegalArgumentException::class.java) { store.restore(signed(3, otherKey)) }
            assertTrue(store.restore(signed(2, key).copy(active = true)).active)
            assertEquals(2, store.read(v1.id).version)
        }
    }

    private fun decodedUnsigned(version: Int): PolicyPack = PolicyPackCodec.decode(PolicyPackCodec.encode(module(version)))

    private fun signed(version: Int, key: KeyPair): PolicyPack {
        val pack = module(version)
        val payload = PolicyPackCodec.canonicalPayload(pack.id, pack.name, pack.version, pack.description, pack.rules)
        val signature = Signature.getInstance("Ed25519").run {
            initSign(key.private)
            update(payload.toByteArray(Charsets.UTF_8))
            sign()
        }
        val encoder = Base64.getEncoder()
        return PolicyPackCodec.decode(PolicyPackCodec.encode(pack.copy(
            signatureAlgorithm = "Ed25519", signaturePublicKey = encoder.encodeToString(key.public.encoded),
            signatureValue = encoder.encodeToString(signature),
        )))
    }
}
