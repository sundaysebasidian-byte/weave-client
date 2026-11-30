package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.util.Locale

/** New app-owned labels scoped to configuration and module reviews. */
@Composable
internal fun rememberLaneACopy(): (String) -> String {
    val tag = LocalStagedWeaveLocale.current?.languageTag
        ?: LocalReleasedAppCopy.current?.renderer?.languageTag
        ?: LocalWeaveLanguage.current.localeTag
    return remember(tag) {
        { text -> laneALocalize(text, tag) }
    }
}

internal fun laneALocalize(text: String, tag: String): String {
    val variant = Locale.forLanguageTag(tag)
    val column = when (variant.language) {
        "zh" -> if (variant.script == "Hant" || variant.country in setOf("TW", "HK", "MO")) 1 else 0
        "ja" -> 3; "fr" -> 4; "de" -> 5; "es" -> 6; "ko" -> 7; "ar" -> 8; "hi" -> 9; "ru" -> 10
        else -> 2
    }
    return laneACopyRows[text]?.get(column) ?: text
}

private val laneACopyRows = """
模块变更预览|模組變更預覽|Module changes|モジュールの変更|Modifications du module|Moduländerungen|Cambios del módulo|모듈 변경 사항|تغييرات الوحدة|मॉड्यूल बदलाव|Изменения модуля
来源：本地文件。仅能更改匹配流量的路由。导入后需手动启用。|來源：本機檔案。僅能更改相符流量的路由。匯入後須手動啟用。|Local file. Can only route matching traffic. Enable manually after import.|ローカルファイル。該当する通信の経路のみ変更できます。読み込み後に手動で有効にします。|Fichier local. Ne modifie que le routage du trafic correspondant. Activation manuelle après import.|Lokale Datei. Nur passender Verkehr wird umgeleitet. Nach dem Import manuell aktivieren.|Archivo local. Solo modifica las rutas del tráfico coincidente. Activa manualmente tras importar.|로컬 파일입니다. 일치하는 트래픽의 경로만 바꿉니다. 가져온 후 직접 켜세요.|ملف محلي. يغير مسار الحركة المطابقة فقط. فعّله يدويًا بعد الاستيراد.|स्थानीय फ़ाइल। केवल मिलते ट्रैफ़िक का मार्ग बदलती है। आयात के बाद स्वयं चालू करें।|Локальный файл, меняет только маршрут совпавшего трафика. После импорта включается вручную.
导入会替换并停用当前版本。|匯入會取代並停用目前版本。|Import replaces and disables the current version.|読み込むと現在のバージョンが置き換わり、無効になります。|L’importation remplace et désactive la version actuelle.|Der Import ersetzt und deaktiviert die aktuelle Version.|La importación reemplaza y desactiva la versión actual.|가져오면 현재 버전이 교체되고 비활성화됩니다.|يستبدل الاستيراد الإصدار الحالي ويعطّله.|आयात मौजूदा संस्करण को बदलकर बंद कर देता है।|Импорт заменит и отключит текущую версию.
规则权限|規則權限|Rule capabilities|ルールの権限|Portée des règles|Regelbefugnisse|Capacidades de las reglas|규칙 권한|صلاحيات القواعد|नियम की क्षमताएँ|Возможности правил
按匹配类型和动作比较去重后的规则数。|依比對類型及動作比較去重後的規則數。|Compare unique rule counts by match type and action.|照合タイプと処理ごとに、重複を除いたルール数を比較します。|Comparez le nombre de règles uniques par type de correspondance et par action.|Vergleicht eindeutige Regeln nach Kriterium und Aktion.|Compara el número de reglas únicas por tipo de coincidencia y acción.|일치 유형과 동작별로 중복을 제외한 규칙 수를 비교합니다.|قارن عدد القواعد الفريدة حسب نوع المطابقة والإجراء.|मिलान के प्रकार और कार्रवाई के अनुसार अलग-अलग नियमों की संख्या देखें।|Сравнение числа уникальных правил по типу совпадения и действию.
无发布者签名|無發布者簽章|No publisher signature|発行者の署名なし|Pas de signature de l’éditeur|Keine Herausgebersignatur|Sin firma del editor|게시자 서명 없음|بلا توقيع للناشر|प्रकाशक के हस्ताक्षर नहीं|Без подписи издателя
首次使用，请独立核对签名密钥|首次使用，請獨立核對簽章金鑰|First use: verify the signing key independently.|初回使用時は署名鍵を別の経路で確認してください。|Première utilisation : vérifiez la clé par un autre moyen.|Erste Verwendung: Signaturschlüssel unabhängig prüfen.|Primer uso: comprueba la clave de firma por otro medio.|처음 사용합니다. 다른 경로로 서명 키를 확인하세요.|أول استخدام: تحقق من مفتاح التوقيع بشكل مستقل.|पहला उपयोग: हस्ताक्षर कुंजी अलग माध्यम से जाँचें।|Первое использование: независимо проверьте ключ подписи.
与上次签名密钥一致|與上次簽章金鑰一致|Same signing key as the installed version|導入済みの版と同じ署名鍵|Même clé que la version installée|Gleicher Schlüssel wie bei der installierten Version|Misma clave que la versión instalada|설치된 버전과 같은 서명 키|نفس مفتاح توقيع الإصدار المثبت|स्थापित संस्करण की हस्ताक्षर कुंजी से मेल|Ключ совпадает с установленной версией
规则顺序已改变|規則順序已變更|Rule order changed|ルールの順序が変わりました|Ordre des règles modifié|Regelreihenfolge geändert|Cambió el orden de las reglas|규칙 순서가 바뀜|تغير ترتيب القواعد|नियमों का क्रम बदला|Порядок правил изменился
策略包格式、版本或签名不符合要求|策略包格式、版本或簽章不符合要求|Policy format, version or signature not accepted|形式、版、または署名を確認してください|Format, version ou signature du module refusés|Format, Version oder Signatur nicht akzeptiert|Formato, versión o firma no válidos|정책 형식, 버전 또는 서명을 확인하세요|تنسيق الحزمة أو إصدارها أو توقيعها غير مقبول|पैकेज प्रारूप, संस्करण या हस्ताक्षर अस्वीकार्य|Недопустимый формат, версия или подпись пакета
我已核对发布者密钥|我已核對發行者金鑰|I checked the publisher key|公開元の鍵を確認しました|J’ai vérifié la clé de l’éditeur|Ich habe den Herausgeberschlüssel geprüft|He verificado la clave del editor|게시자 키를 확인했습니다|تحققت من مفتاح الناشر|मैंने प्रकाशक की कुंजी जाँच ली है|Я проверил ключ издателя
路由方案|路由方案|Routing presets|経路設定プリセット|Profils de routage|Routing-Profile|Perfiles de enrutamiento|라우팅 프리셋|إعدادات التوجيه المسبقة|रूटिंग प्रीसेट|Профили маршрутизации
仅保存下列四项设置，不包含节点、密钥或完整配置。|只儲存下列四項設定，不包含節點、金鑰或完整設定檔。|Saves only these four settings, not nodes, keys, or a full configuration.|保存するのは次の4項目のみです。ノード、鍵、完全な設定は含まれません。|Enregistre uniquement ces quatre réglages, pas les nœuds, les clés ni la configuration complète.|Speichert nur diese vier Einstellungen, keine Knoten, Schlüssel oder vollständige Konfiguration.|Guarda solo estos cuatro ajustes, sin nodos, claves ni la configuración completa.|아래 네 가지 설정만 저장합니다. 노드, 키 또는 전체 구성은 포함하지 않습니다.|يحفظ هذه الإعدادات الأربعة فقط، لا العُقد أو المفاتيح أو التهيئة الكاملة.|केवल ये चार सेटिंग सहेजता है, नोड, कुंजियाँ या पूरा कॉन्फ़िगरेशन नहीं।|Сохраняет только эти четыре настройки, без узлов, ключей и полной конфигурации.
载入上一方案|載入上一方案|Load previous preset|前の設定を読み込む|Charger le profil précédent|Vorheriges Profil laden|Cargar el perfil anterior|이전 프리셋 불러오기|تحميل الإعداد المسبق السابق|पिछला प्रीसेट लोड करें|Загрузить предыдущий профиль
与当前方案的差异|與目前方案的差異|Changes from current settings|現在の設定との差分|Différences avec les réglages actuels|Änderungen gegenüber den aktuellen Einstellungen|Cambios respecto a los ajustes actuales|현재 설정과의 차이|الفروق عن الإعدادات الحالية|मौजूदा सेटिंग से बदलाव|Отличия от текущих настроек
没有变化|沒有變化|No changes|変更なし|Aucun changement|Keine Änderungen|No hay cambios|변경 사항 없음|لا تغييرات|कोई बदलाव नहीं|Без изменений
保存到方案|儲存至方案|Save to preset|プリセットに保存|Enregistrer dans le profil|In Profil speichern|Guardar en el perfil|프리셋에 저장|الحفظ في إعداد مسبق|प्रीसेट में सहेजें|Сохранить в профиль
覆盖方案|覆寫方案|Replace preset|プリセットを上書き|Remplacer le profil|Profil ersetzen|Reemplazar perfil|프리셋 덮어쓰기|استبدال الإعداد المسبق|प्रीसेट बदलें|Заменить профиль
方案已保存|方案已儲存|Preset saved|プリセットを保存しました|Profil enregistré|Profil gespeichert|Perfil guardado|프리셋을 저장했습니다|تم حفظ الإعداد المسبق|प्रीसेट सहेजा गया|Профиль сохранён
重新载入方案|重新載入方案|Reload presets|プリセットを再読み込み|Recharger les profils|Profile neu laden|Volver a cargar los perfiles|프리셋 다시 불러오기|إعادة تحميل الإعدادات المسبقة|प्रीसेट फिर लोड करें|Перезагрузить профили
切换到此方案|切換至此方案|Apply this preset|この設定に切り替える|Appliquer ce profil|Dieses Profil anwenden|Aplicar este perfil|이 프리셋 적용|تطبيق هذا الإعداد المسبق|इस प्रीसेट को लागू करें|Применить профиль
对照预览|對照預覽|Review changes|変更を確認|Vérifier les modifications|Änderungen prüfen|Revisar los cambios|변경 사항 검토|مراجعة التغييرات|बदलाव देखें|Проверить изменения
本地方案未能读取或保存，请重新载入。|無法讀取或儲存本機方案，請重新載入。|Could not read or save local presets. Reload and try again.|ローカル設定の読み込みまたは保存に失敗しました。再読み込みしてください。|Impossible de lire ou d’enregistrer les profils locaux. Rechargez-les et réessayez.|Lokale Profile konnten nicht gelesen oder gespeichert werden. Bitte neu laden.|No se pudieron leer o guardar los perfiles locales. Vuelve a cargarlos.|로컬 프리셋을 읽거나 저장하지 못했습니다. 다시 불러오세요.|تعذرت قراءة الإعدادات المحلية المسبقة أو حفظها. أعد تحميلها.|स्थानीय प्रीसेट पढ़ या सहेज नहीं सके। फिर लोड करें।|Не удалось прочитать или сохранить локальные профили. Перезагрузите их.
""".trimIndent().lineSequence().map { it.split('|') }.associateBy { it.first() }
