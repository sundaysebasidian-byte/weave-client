package io.weave.client.core.share

import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** One proxy account that a receiving device may set up from the guide page. */
internal data class GuideAccess(
    val user: String,
    val password: String,
    val port: Int,
    /** When a temporary account ends; null for the permanent one. */
    val endsAt: Instant? = null,
) {
    override fun toString() = "GuideAccess(port=$port)"
}

/**
 * The page that a receiving device opens to set itself up. Its address contains a key derived from the
 * account, so nothing has to be stored and the page ends together with the account.
 */
internal object ShareGuide {
    const val PORT = 7892
    private val KEY = Regex("[0-9a-f]{32}")

    fun key(user: String, password: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password.toByteArray(), "HmacSHA256")) }
        return mac.doFinal("weave-share-guide:$user".toByteArray()).take(16).joinToString("") { "%02x".format(it) }
    }

    fun url(address: String, user: String, password: String) = "http://${literal(address)}:$PORT/${key(user, password)}/"

    fun literal(address: String) = if (':' in address) "[$address]" else address

    enum class Device { APPLE_MOBILE, MAC, WINDOWS, ANDROID, HARMONY, LINUX }

    fun device(agent: String): Device? = when {
        "iPhone" in agent || "iPad" in agent || "iPod" in agent -> Device.APPLE_MOBILE
        agent.contains("HarmonyOS", true) || agent.contains("OpenHarmony", true) -> Device.HARMONY
        "Android" in agent -> Device.ANDROID
        "Windows" in agent -> Device.WINDOWS
        // iPadOS introduces itself as a Mac; the page lists both next to each other.
        "Macintosh" in agent -> Device.MAC
        "Linux" in agent || "CrOS" in agent -> Device.LINUX
        else -> null
    }

    class Reply(val status: Int, val type: String, val body: ByteArray, val attachment: String? = null)

    /** [text] resolves the wording for the receiver's language. */
    fun answer(
        target: String, host: String, wifi: String?, agent: String,
        accounts: List<GuideAccess>, text: (GuideText) -> String,
    ): Reply {
        val path = target.substringBefore('?').removePrefix("/")
        val key = path.substringBefore('/')
        val account = if (!KEY.matches(key)) null else accounts.firstOrNull {
            MessageDigest.isEqual(key(it.user, it.password).toByteArray(), key.toByteArray())
        }
        if (account == null) return page(404, text(GuideText.TITLE), "<p>${html(text(GuideText.EXPIRED))}</p>")
        return when (path.substringAfter('/', "")) {
            "" -> page(200, text(GuideText.TITLE), content(key, host, wifi, device(agent), account, text))
            "proxy.pac" -> Reply(200, "application/x-ns-proxy-autoconfig", pac(host, account.port).toByteArray())
            "weave.mobileconfig" -> {
                val name = parameter(target, "wifi")?.trim()?.takeIf { it.isNotEmpty() && it.toByteArray().size <= 32 && it.none(Char::isISOControl) }
                    ?: return page(400, text(GuideText.TITLE), content(key, host, wifi, Device.APPLE_MOBILE, account, text))
                Reply(200, "application/x-apple-aspen-config", profile(key, host, name, account).toByteArray(), "weave.mobileconfig")
            }
            else -> page(404, text(GuideText.TITLE), "<p>${html(text(GuideText.EXPIRED))}</p>")
        }
    }

    private fun parameter(target: String, name: String): String? = target.substringAfter('?', "").split('&')
        .firstOrNull { it.startsWith("$name=") }
        ?.let { runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrNull() }

    /** Everything but the local network goes through the phone. There is no silent direct fallback. */
    fun pac(host: String, port: Int) = """
        function FindProxyForURL(url, host) {
          if (isPlainHostName(host) || /\.local$/i.test(host) ||
              /^(10|127|192\.168|169\.254|172\.(1[6-9]|2\d|3[01]))(\.\d+)+$/.test(host)) return "DIRECT";
          return "PROXY ${literal(host)}:$port";
        }
    """.trimIndent() + "\n"

    fun profile(key: String, host: String, wifi: String, account: GuideAccess): String {
        fun id(part: String) = UUID.nameUUIDFromBytes("$key/$part".toByteArray()).toString().uppercase()
        val removal = account.endsAt?.let { "<key>RemovalDate</key><date>${it.truncatedTo(ChronoUnit.SECONDS)}</date>" }.orEmpty()
        return """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>PayloadType</key><string>Configuration</string>
<key>PayloadVersion</key><integer>1</integer>
<key>PayloadIdentifier</key><string>io.weave.client.share</string>
<key>PayloadUUID</key><string>${id("profile")}</string>
<key>PayloadDisplayName</key><string>Weave Share</string>
$removal
<key>PayloadContent</key><array><dict>
<key>PayloadType</key><string>com.apple.wifi.managed</string>
<key>PayloadVersion</key><integer>1</integer>
<key>PayloadIdentifier</key><string>io.weave.client.share.wifi</string>
<key>PayloadUUID</key><string>${id("wifi")}</string>
<key>PayloadDisplayName</key><string>${html(wifi)}</string>
<key>SSID_STR</key><string>${html(wifi)}</string>
<key>HIDDEN_NETWORK</key><false/>
<key>AutoJoin</key><true/>
<key>EncryptionType</key><string>Any</string>
<key>ProxyType</key><string>Manual</string>
<key>ProxyServer</key><string>${html(host)}</string>
<key>ProxyServerPort</key><integer>${account.port}</integer>
<key>ProxyUsername</key><string>${html(account.user)}</string>
<key>ProxyPassword</key><string>${html(account.password)}</string>
</dict></array>
</dict></plist>
"""
    }

    private fun content(
        key: String, host: String, wifi: String?, current: Device?, account: GuideAccess, text: (GuideText) -> String,
    ) = buildString {
        fun value(label: GuideText, value: String) = append("<dt>${html(text(label))}</dt><dd>${html(value)}</dd>")
        val setup = "http://${literal(host)}:$PORT/$key/proxy.pac"
        for (device in Device.entries.sortedByDescending { it == current }) {
            append("<details${if (device == current) " open" else ""}><summary>${html(NAMES.getValue(device))}</summary>")
            when (device) {
                Device.APPLE_MOBILE -> {
                    append("<p>${html(text(GuideText.APPLE_MOBILE))}</p><form action=\"/$key/weave.mobileconfig\"><label>${html(text(GuideText.WIFI_NAME))}")
                    append("<input name=\"wifi\" required maxlength=\"32\" autocomplete=\"off\" autocapitalize=\"off\" value=\"${html(wifi.orEmpty())}\"></label>")
                    append("<button>${html(text(GuideText.DOWNLOAD))}</button></form><p>${html(text(GuideText.APPLE_MANUAL))}</p>")
                }
                Device.MAC -> append("<p>${html(text(GuideText.MAC))}</p>")
                Device.WINDOWS -> append("<p>${html(text(GuideText.WINDOWS))}</p>")
                Device.ANDROID -> append("<p>${html(text(GuideText.ANDROID))}</p>")
                Device.HARMONY -> append("<p>${html(text(GuideText.HARMONY))}</p>")
                Device.LINUX -> append("<p>${html(text(GuideText.LINUX))}</p>")
            }
            if (device != Device.APPLE_MOBILE) append("<dl>").also { value(GuideText.SETUP_ADDRESS, setup) }.append("</dl>")
            append("</details>")
        }
        append("<dl class=\"account\">")
        value(GuideText.SERVER, host)
        value(GuideText.PORT, account.port.toString())
        value(GuideText.USER, account.user)
        value(GuideText.PASSWORD, account.password)
        append("</dl><p class=\"note\">${html(text(GuideText.REMOVE))}</p>")
    }

    private fun page(status: Int, title: String, content: String) = Reply(status, "text/html; charset=utf-8", """<!DOCTYPE html>
<html dir="${if (title.firstOrNull { it.isLetter() }?.directionality == CharDirectionality.RIGHT_TO_LEFT_ARABIC) "rtl" else "ltr"}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Weave Share</title><style>
:root{color-scheme:light dark;--ink:#1d2730;--soft:#5b6670;--ground:#f5f7f9;--card:#fff;--line:#dde3e8;--key:#2f4858;--on:#fff}
@media(prefers-color-scheme:dark){:root{--ink:#e8edf0;--soft:#a3afb8;--ground:#101418;--card:#1a2026;--line:#2c353d;--key:#a9c7d8;--on:#10222d}}
*{box-sizing:border-box}body{margin:0;background:var(--ground);color:var(--ink);font:16px/1.55 system-ui,sans-serif}
main{max-width:34rem;margin:auto;padding:2.2rem 1.1rem 3rem}h1{font:500 1.7rem/1.25 Georgia,"Noto Serif",serif;margin:0 0 1.3rem}
details,.account{background:var(--card);border:1px solid var(--line);border-radius:18px;margin:0 0 .7rem;padding:0 1.1rem}
summary{cursor:pointer;padding:.85rem 0;font-weight:600}details[open]{padding-bottom:.6rem}p{margin:.2rem 0 .8rem}
label{display:block;font-size:.85rem;color:var(--soft)}input{display:block;width:100%;margin:.25rem 0 .7rem;padding:.7rem .8rem;border:1px solid var(--line);border-radius:12px;background:var(--ground);color:var(--ink);font-size:1rem}
button{width:100%;margin-bottom:.9rem;padding:.75rem;border:0;border-radius:999px;background:var(--key);color:var(--on);font:600 1rem system-ui,sans-serif}
dl{margin:0}.account{padding:.8rem 1.1rem;margin-top:1.3rem}dt{font-size:.8rem;color:var(--soft)}
dd{margin:0 0 .6rem;font-family:ui-monospace,monospace;font-size:.92rem;overflow-wrap:anywhere;-webkit-user-select:all;user-select:all;direction:ltr;text-align:start}
.note{color:var(--soft);font-size:.88rem;margin-top:1rem}</style></head><body><main><h1>${html(title)}</h1>$content</main></body></html>
""".toByteArray())

    private val NAMES = mapOf(
        Device.APPLE_MOBILE to "iPhone · iPad", Device.MAC to "Mac", Device.WINDOWS to "Windows",
        Device.ANDROID to "Android", Device.HARMONY to "HarmonyOS", Device.LINUX to "Linux",
    )

    internal fun html(text: String) = buildString(text.length) {
        for (c in text) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(c)
        }
    }
}

internal enum class GuideText {
    TITLE, EXPIRED, APPLE_MOBILE, WIFI_NAME, DOWNLOAD, APPLE_MANUAL, MAC, WINDOWS, ANDROID, LINUX,
    HARMONY, SETUP_ADDRESS, SERVER, PORT, USER, PASSWORD, REMOVE,
}
