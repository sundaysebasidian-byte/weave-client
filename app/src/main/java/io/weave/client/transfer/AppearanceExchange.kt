package io.weave.client.transfer

import io.weave.client.domain.WeavePalette
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** User-carried request/reply. No device address, profile, or subscription ever enters this codec. */
internal object AppearanceExchange {
    private const val REQUEST = "weave-look1.request."
    private const val RESPONSE = "weave-look1.reply."
    private val rng = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()
    private val nonce = Regex("[A-Za-z0-9_-]{32}")
    private val p256: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
    }

    fun request(): String = REQUEST + encoder.encodeToString(ByteArray(24).also(rng::nextBytes))

    private fun challenge(request: String): String {
        require(request.startsWith(REQUEST))
        return request.removePrefix(REQUEST).also { require(nonce.matches(it)) }
    }

    private fun fingerprint(key: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(key).joinToString("") { "%02x".format(it) }

    fun displayPin(pin: String): String = pin.take(24).uppercase().chunked(4).joinToString(" ")

    data class Reply(val text: String, val pin: String)
    fun reply(request: String, palette: WeavePalette, identity: KeyPair): Reply {
        val key = identity.public.encoded
        val body = RESPONSE + listOf(challenge(request), palette.name, encoder.encodeToString(key)).joinToString(".")
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(identity.private)
        signer.update(body.toByteArray(Charsets.US_ASCII))
        return Reply(body + "." + encoder.encodeToString(signer.sign()), fingerprint(key))
    }

    class Preview internal constructor(val palette: WeavePalette, val pin: String)
    fun preview(request: String, reply: String, trustedPin: String?): Preview {
        require(reply.length <= 512 && reply.startsWith(RESPONSE))
        val parts = reply.removePrefix(RESPONSE).split('.')
        require(parts.size == 4 && parts[0] == challenge(request))
        val palette = WeavePalette.valueOf(parts[1])
        fun field(index: Int, max: Int): ByteArray {
            require(parts[index].length in 1..max)
            return decoder.decode(parts[index]).also { require(encoder.encodeToString(it) == parts[index]) }
        }
        val key = field(2, 160)
        val pin = fingerprint(key)
        require(trustedPin == null || trustedPin == pin)
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)) as ECPublicKey
        val params = pub.params
        require(params.curve == p256.curve && params.generator == p256.generator &&
            params.order == p256.order && params.cofactor == p256.cofactor && pub.encoded.contentEquals(key))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(pub)
        verifier.update(reply.substringBeforeLast('.').toByteArray(Charsets.US_ASCII))
        require(verifier.verify(field(3, 100)))
        return Preview(palette, pin)
    }
}

/** A request belongs to this open receiver; acceptance takes the unmodified preview exactly once. */
internal class AppearanceInbox {
    private var request: String? = null
    private var reviewed: AppearanceExchange.Preview? = null

    fun begin(): String = AppearanceExchange.request().also { reviewed = null; request = it }
    fun close() { reviewed = null; request = null }

    fun review(reply: String, pin: String?): AppearanceExchange.Preview {
        reviewed = null
        return AppearanceExchange.preview(requireNotNull(request), reply, pin).also { reviewed = it }
    }

    fun accept(preview: AppearanceExchange.Preview, pin: String?, confirmedNewPeer: Boolean) {
        require(request != null && reviewed === preview)
        require(if (pin == null) confirmedNewPeer else preview.pin == pin)
        close()
    }
}

internal data class ReviewedPaletteChange(val before: WeavePalette, val after: WeavePalette) {
    fun canApply(current: WeavePalette) = before == current
    fun apply(current: WeavePalette, select: (WeavePalette) -> Unit) {
        check(canApply(current)) { "Local palette changed since preview" }
        select(after)
    }
}
