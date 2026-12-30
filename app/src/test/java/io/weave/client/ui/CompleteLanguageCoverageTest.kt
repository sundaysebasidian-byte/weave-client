package io.weave.client.ui

import io.weave.client.domain.WeaveLanguage
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class CompleteLanguageCoverageTest {
    @Test
    fun `visible copy and errors render without Chinese fallback`() {
        val sourceStrings = visibleSourceFiles()
            .flatMap { file ->
                val text = file.readText()
                // Region aliases are search data, never labels.
                val source = if (file.name == "ExitMonogram.kt") {
                    text.replace(Regex("(?s)private val regions by lazy .*?\n    }"), "")
                } else text
                stringLiterals(source)
            }
            .filter(::isAuditableChineseLiteral)
            .toSortedSet()

        assertTrue("language audit did not find UI source strings", sourceStrings.isNotEmpty())
        fun checkCoverage(language: String, render: (String) -> String) {
            val remaining = sourceStrings.filter { source -> render(source).any(::isHanCharacter) }
            assertTrue(
                "$language left ${remaining.size} Chinese UI strings:\n${remaining.joinToString("\n")}",
                remaining.isEmpty(),
            )
        }
        for (language in listOf(WeaveLanguage.ENGLISH, WeaveLanguage.FRENCH, WeaveLanguage.GERMAN)) {
            checkCoverage(language.name) { localizeWeaveText(it, language) }
        }
        for (tag in listOf("ar", "es", "hi", "ko", "ru")) {
            val locale = StagedComposeLocaleTest.catalog(tag)
            checkCoverage(tag) { localizeStagedWeaveText(it, locale) }
        }
    }

    @Test fun localizedErrorsAndNamedSlotsRetainTheirArguments() {
        fun verify(tag: String, render: (String) -> String) {
            for (key in listOf("订阅下载超时", "无法连接订阅服务器", "订阅端口无效",
                "订阅服务器解析到了本机或私有网络地址", "未命名订阅")) {
                val translated = render(key)
                assertTrue("$tag: $key", translated.isNotBlank() && translated != key)
                if (tag != "en") assertTrue("$tag: $key", translated != localizeWeaveText(key, WeaveLanguage.ENGLISH))
            }
            val status = render("HTTP 201 · 预期 HTTP 204")
            assertTrue(tag, "201" in status && "204" in status && "预期" !in status)
            assertTrue(tag, "unit.yaml" in render("无法替换文件：unit.yaml"))
            assertTrue(tag, render("未命名订阅") in render("已安全导入「未命名订阅」"))
            assertTrue(tag, "42" in render("已选 42 个节点"))
            assertTrue(tag, "默认出口" !in render("默认出口 使用的策略组包含已失效的节点"))
        }
        for (language in WeaveLanguage.entries - WeaveLanguage.SIMPLIFIED_CHINESE) {
            verify(language.localeTag) { localizeWeaveText(it, language) }
        }
        for (tag in listOf("ar", "es", "hi", "ko", "ru")) {
            val locale = StagedComposeLocaleTest.catalog(tag)
            verify(tag) { localizeStagedWeaveText(it, locale) }
        }
    }

    @Test fun malformedOpenVpnInlineBlockHasNativeCopyInEveryLanguage() {
        val source = "OpenVPN 内嵌配置缺少结束标签"
        val expected = mapOf(
            "zh-CN" to "OpenVPN 内嵌配置缺少结束标签",
            "zh-TW" to "OpenVPN 內嵌設定缺少結束標籤",
            "en" to "The embedded OpenVPN configuration is missing a closing tag",
            "ja" to "OpenVPN の埋め込み設定に終了タグがありません",
            "fr" to "Il manque une balise de fermeture dans la configuration OpenVPN intégrée",
            "de" to "In der eingebetteten OpenVPN-Konfiguration fehlt ein End-Tag",
            "es" to "Falta una etiqueta de cierre en la configuración OpenVPN incrustada",
            "ko" to "OpenVPN 내장 구성에 닫는 태그가 없습니다",
            "ar" to "يفتقد إعداد OpenVPN المضمّن وسم إغلاق",
            "hi" to "एम्बेड किए गए OpenVPN कॉन्फ़िगरेशन में समापन टैग नहीं है",
            "ru" to "Во встроенной конфигурации OpenVPN отсутствует закрывающий тег",
        )
        for (language in WeaveLanguage.entries) {
            org.junit.Assert.assertEquals(language.localeTag, expected.getValue(language.localeTag),
                localizeWeaveText(source, language))
        }
        for (tag in listOf("ar", "es", "hi", "ko", "ru")) {
            org.junit.Assert.assertEquals(tag, expected.getValue(tag),
                localizeStagedWeaveText(source, StagedComposeLocaleTest.catalog(tag)))
        }
    }

    @Test fun malformedCompressedSubscriptionHasDistinctNativeCopyInEveryLanguage() {
        val error = org.junit.Assert.assertThrows(io.weave.client.subscription.SubscriptionImportException::class.java) {
            io.weave.client.subscription.SubscriptionResponseBody.read(
                java.io.ByteArrayInputStream("corrupt zlib".toByteArray()), "deflate", 4096,
            )
        }
        org.junit.Assert.assertTrue(error.cause is java.util.zip.ZipException)
        val source = requireNotNull(error.message)
        val expected = mapOf(
            "zh-CN" to "订阅压缩内容无效",
            "zh-TW" to "訂閱壓縮內容無效",
            "en" to "Invalid compressed subscription data",
            "ja" to "購読の圧縮データが無効です",
            "fr" to "Les données compressées de l’abonnement sont invalides",
            "de" to "Die komprimierten Abonnementdaten sind ungültig",
            "es" to "Los datos comprimidos de la suscripción no son válidos",
            "ko" to "압축된 구독 데이터가 올바르지 않습니다",
            "ar" to "بيانات الاشتراك المضغوطة غير صالحة",
            "hi" to "सदस्यता का संपीड़ित डेटा अमान्य है",
            "ru" to "Сжатые данные подписки недействительны",
        )
        for (language in WeaveLanguage.entries) {
            val localized = localizeWeaveText(source, language)
            org.junit.Assert.assertEquals(language.localeTag, expected.getValue(language.localeTag), localized)
            org.junit.Assert.assertNotEquals(localizeWeaveText("订阅压缩格式不受支持", language), localized)
        }
        for (tag in listOf("ar", "es", "hi", "ko", "ru")) {
            val locale = StagedComposeLocaleTest.catalog(tag)
            val localized = localizeStagedWeaveText(source, locale)
            org.junit.Assert.assertEquals(tag, expected.getValue(tag), localized)
            org.junit.Assert.assertNotEquals(localizeStagedWeaveText("订阅压缩格式不受支持", locale), localized)
        }
    }

    private fun visibleSourceFiles(): List<File> {
        val tables = setOf("Language.kt", "LanguageV2.kt", "LanguageRouteReview.kt",
            "LanguageSubscriptionPolicyCopy.kt", "NodeReviewCopy.kt", "LaneALocalCopy.kt")
        return resolveModuleFile("src/main/java").walkTopDown().filter {
            it.isFile && it.extension in setOf("kt", "java") && it.name !in tables
        }.toList()
    }

    private fun resolveModuleFile(path: String): File =
        File(path).takeIf(File::exists) ?: File("app", path)

    private fun isAuditableChineseLiteral(value: String): Boolean =
        value.any(::isHanCharacter) && value !in WeaveLanguage.entries.map(WeaveLanguage::nativeLabel)

    private fun isHanCharacter(value: Char): Boolean =
        value.code in 0x3400..0x4DBF || value.code in 0x4E00..0x9FFF

    // Scan rather than recursively matching a whole file (including large HTML payloads).
    private fun stringLiterals(source: String): List<String> {
        val literals = mutableListOf<String>()
        var index = 0
        fun skipThrough(end: String) {
            val next = source.indexOf(end, index + 1)
            index = if (next < 0) source.length else next + end.length
        }
        fun scan(template: Boolean) {
            var depth = 1
            while (index < source.length) {
                when {
                    source.startsWith("//", index) -> skipThrough("\n")
                    source.startsWith("/*", index) -> skipThrough("*/")
                    source.startsWith("'\\'", index) -> index += 4
                    source[index] == '\'' -> skipThrough("'")
                    template && source[index] == '{' -> {
                        depth++
                        index++
                    }
                    template && source[index] == '}' -> {
                        index++
                        if (--depth == 0) return
                    }
                    source[index] != '"' -> index++
                    else -> {
                        val delimiter = if (source.startsWith("\"\"\"", index)) "\"\"\"" else "\""
                        index += delimiter.length
                        val literal = StringBuilder()
                        while (index < source.length && !source.startsWith(delimiter, index)) {
                            when {
                                source.startsWith("\${", index) -> {
                                    index += 2
                                    scan(template = true)
                                    literal.append('2')
                                }
                                source[index] == '$' && source.getOrNull(index + 1)?.isLetter() == true -> {
                                    val start = ++index
                                    while (index < source.length && (source[index].isLetterOrDigit() || source[index] == '_')) index++
                                    // Protocol names have a constrained recognizer, unlike arbitrary counts.
                                    literal.append(when (source.substring(start, index)) {
                                        "scheme", "type", "protocol" -> "ss"
                                        else -> "2"
                                    })
                                }
                                source[index] == '\\' && delimiter.length == 1 -> {
                                    index++
                                    if (index < source.length) literal.append(source[index++])
                                }
                                else -> literal.append(source[index++])
                            }
                        }
                        index += delimiter.length
                        literals.add(literal.toString())
                    }
                }
            }
        }
        scan(template = false)
        return literals
    }
}
