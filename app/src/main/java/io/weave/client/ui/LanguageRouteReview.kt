package io.weave.client.ui

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal fun routeReviewCopy(source: String, tag: String): String? =
    routeReviewRows[source]?.get(reviewLocaleColumn(tag))

private val reviewLocaleColumns = ConcurrentHashMap<String, Int>(16)

internal fun reviewLocaleColumn(tag: String): Int =
    reviewLocaleColumns[tag] ?: run {
        val variant = Locale.forLanguageTag(tag)
        val column = when (variant.language) {
            "zh" -> if (variant.script == "Hant" || variant.country in setOf("TW", "HK", "MO")) 1 else 0
            "ja" -> 3; "fr" -> 4; "de" -> 5; "es" -> 6; "ko" -> 7; "ar" -> 8; "hi" -> 9; "ru" -> 10
            else -> 2
        }
        if (reviewLocaleColumns.size < 64) reviewLocaleColumns[tag] = column
        column
    }

private val routeReviewRows by lazy {
    """
检查路由 YAML|檢查路由 YAML|Inspect routing YAML|ルーティング YAML の検査|Vérifier le YAML de routage|Routing-YAML prüfen|Revisar YAML de enrutamiento|라우팅 YAML 검사|فحص YAML للتوجيه|रूटिंग YAML जाँचें|Проверить YAML маршрутизации
只读 · 不保存、不应用、不联网|唯讀 · 不儲存、不套用、不連網|Read only. Nothing is saved, applied, or sent.|読み取り専用。保存・適用・通信なし。|Lecture seule. Rien n’est enregistré, appliqué ni envoyé.|Nur lesen. Nichts wird gespeichert, angewendet oder gesendet.|Solo lectura. No guarda, aplica ni envía nada.|읽기 전용. 저장, 적용, 전송하지 않습니다.|للقراءة فقط. لا حفظ أو تطبيق أو إرسال.|सिर्फ़ पढ़ें। कुछ भी सहेजा, लागू या भेजा नहीं जाता।|Только чтение. Ничего не сохраняется, не применяется и не отправляется.
对照 YAML|對照 YAML|Baseline YAML|比較元 YAML|YAML de référence|Vergleichs-YAML|YAML de referencia|기준 YAML|YAML المرجعي|संदर्भ YAML|Исходный YAML
配置草稿|設定草稿|Draft configuration|設定の下書き|Brouillon de configuration|Konfigurationsentwurf|Borrador de configuración|구성 초안|مسودة الإعداد|कॉन्फ़िगरेशन का मसौदा|Черновик конфигурации
仅支持静态 SOCKS5、select 组和 DOMAIN、DOMAIN-SUFFIX、MATCH。|僅支援靜態 SOCKS5、select 群組及 DOMAIN、DOMAIN-SUFFIX、MATCH。|Supports static SOCKS5, select groups, and DOMAIN, DOMAIN-SUFFIX and MATCH rules only.|静的 SOCKS5、select グループ、DOMAIN、DOMAIN-SUFFIX、MATCH のみ対応。|Seuls SOCKS5 statique, les groupes select et les règles DOMAIN, DOMAIN-SUFFIX et MATCH sont pris en charge.|Nur statisches SOCKS5, select-Gruppen und DOMAIN-, DOMAIN-SUFFIX- oder MATCH-Regeln.|Solo admite SOCKS5 estático, grupos select y reglas DOMAIN, DOMAIN-SUFFIX y MATCH.|정적 SOCKS5, select 그룹, DOMAIN, DOMAIN-SUFFIX, MATCH만 지원합니다.|يدعم SOCKS5 الثابت ومجموعات select وقواعد DOMAIN وDOMAIN-SUFFIX وMATCH فقط.|सिर्फ़ स्थिर SOCKS5, select समूह और DOMAIN, DOMAIN-SUFFIX व MATCH नियम समर्थित हैं।|Только статический SOCKS5, группы select и правила DOMAIN, DOMAIN-SUFFIX и MATCH.
草稿符合此处支持的格式。|草稿符合此處支援的格式。|The draft matches the supported format.|下書きは対応形式です。|Le brouillon respecte le format pris en charge.|Der Entwurf entspricht dem unterstützten Format.|El borrador cumple el formato admitido.|초안이 지원 형식과 일치합니다.|المسودة توافق التنسيق المدعوم.|मसौदा समर्थित प्रारूप में है।|Черновик соответствует поддерживаемому формату.
规则出口变更|規則出口變更|Rule target changes|ルールの転送先変更|Destinations de règles modifiées|Geänderte Regelziele|Cambios de destino de reglas|규칙 대상 변경|تغييرات وجهات القواعد|नियम के लक्ष्य में बदलाव|Изменения целей правил
顺序变更|順序變更|Order changed|順序を変更|Ordre modifié|Reihenfolge geändert|Orden cambiado|순서 변경|تغيّر الترتيب|क्रम बदला|Порядок изменён
配置过长|設定過長|Configuration too long|設定が長すぎます|Configuration trop longue|Konfiguration zu lang|Configuración demasiado larga|구성이 너무 깁니다|الإعداد طويل جدًا|कॉन्फ़िगरेशन बहुत लंबा है|Конфигурация слишком длинная
YAML 格式错误|YAML 格式錯誤|Invalid YAML|YAML の書式が無効|YAML invalide|Ungültiges YAML|YAML no válido|잘못된 YAML|YAML غير صالح|अमान्य YAML|Некорректный YAML
不支持此字段或类型|不支援此欄位或類型|Unsupported field or type|未対応の項目または型|Champ ou type non pris en charge|Feld oder Typ nicht unterstützt|Campo o tipo no admitido|지원하지 않는 필드 또는 형식|حقل أو نوع غير مدعوم|फ़ील्ड या प्रकार समर्थित नहीं है|Неподдерживаемое поле или тип
存在重复项|存在重複項目|Duplicate item|重複項目|Élément en double|Doppelter Eintrag|Elemento duplicado|중복 항목|عنصر مكرر|दोहराया आइटम|Повторяющийся элемент
缺少必填项或值无效|缺少必填項或值無效|Missing required item or invalid value|必須項目がないか値が無効です|Élément requis manquant ou valeur invalide|Pflichtangabe fehlt oder Wert ist ungültig|Falta un campo obligatorio o su valor no es válido|필수 항목이 없거나 값이 잘못되었습니다|عنصر مطلوب مفقود أو قيمة غير صالحة|आवश्यक आइटम नहीं है या मूल्य अमान्य है|Нет обязательного поля или значение недопустимо
引用不存在|參照不存在|Unknown reference|参照先がありません|Référence introuvable|Unbekannte Referenz|Referencia desconocida|참조를 찾을 수 없음|مرجع غير معروف|संदर्भ नहीं मिला|Неизвестная ссылка
MATCH 须为最后一条规则|MATCH 須為最後一條規則|MATCH must be the final rule|MATCH は最後のルールにしてください|MATCH doit être la dernière règle|MATCH muss die letzte Regel sein|MATCH debe ser la última regla|MATCH는 마지막 규칙이어야 합니다|يجب أن تكون MATCH القاعدة الأخيرة|MATCH अंतिम नियम होना चाहिए|MATCH должно быть последним правилом
验证草稿|驗證草稿|Validate draft|下書きを検証|Vérifier le brouillon|Entwurf prüfen|Validar borrador|초안 확인|التحقق من المسودة|मसौदे की जाँच करें|Проверить черновик
返回编辑|返回編輯|Back to editing|編集に戻る|Revenir à l’édition|Zurück zur Bearbeitung|Volver a editar|편집으로 돌아가기|العودة إلى التحرير|संपादन पर लौटें|Вернуться к правке
预览差异|預覽差異|Preview differences|差分を表示|Afficher les différences|Unterschiede anzeigen|Ver diferencias|차이 미리 보기|معاينة الفروق|अंतर देखें|Показать различия
完全覆盖|完全覆蓋|Fully covered|完全に包含|Entièrement couverte|Vollständig abgedeckt|Cubierta por completo|완전히 포함됨|تغطية كاملة|पूर्ण कवरेज|Полное покрытие
部分重叠|部分重疊|Partial overlap|一部重複|Chevauchement partiel|Teilweise überlappt|Solapamiento parcial|일부 겹침|تداخل جزئي|आंशिक ओवरलैप|Частичное пересечение
本地规则先于地域直连；仅当两者都匹配时才覆盖。未查询地域库。|本地規則先於地域直連；僅當兩者都匹配時才覆蓋。未查詢地域庫。|Local rules run before regional direct rules. An override is possible only if both match; geodata was not queried.|ローカルルールは地域直結より先です。両方に一致した場合のみ優先されます。地域データは未照会です。|Les règles locales précèdent les règles régionales directes. Priorité seulement si les deux correspondent ; géodonnées non consultées.|Lokale Regeln gehen regionalen Direktregeln vor, falls beide passen. Geodaten wurden nicht abgefragt.|Las reglas locales preceden a las regionales directas. Solo se imponen si ambas coinciden; no se consultaron geodatos.|로컬 규칙이 지역 직접 연결보다 먼저 적용됩니다. 둘 다 일치해야 우선하며 지역 DB는 조회하지 않았습니다.|تسبق القاعدة المحلية الاتصال الإقليمي المباشر فقط عند تطابق القاعدتين. لم تُفحص البيانات الجغرافية.|स्थानीय नियम क्षेत्रीय सीधे रूट से पहले आता है। दोनों मेल खाएँ तभी बदलाव होगा; भू-डेटा नहीं जाँचा गया।|Локальное правило предшествует региональному прямому маршруту. Приоритет действует, только если совпали оба; геоданные не проверялись.
缺少实测依据|缺少實測依據|Insufficient measurements|測定結果が不足|Mesures insuffisantes|Messdaten fehlen|Mediciones insuficientes|측정값 부족|قياسات غير كافية|माप अपर्याप्त|Недостаточно измерений
手动推荐|手動推薦|Manual recommendation|手動の推奨|Suggestion manuelle|Manuelle Empfehlung|Sugerencia manual|수동 추천|اقتراح يدوي|मैन्युअल सुझाव|Ручная рекомендация
仅参考探测延迟；服务可用性、UDP 和带宽未验证。|僅參考探測延遲；服務可用性、UDP 和頻寬未驗證。|Based on probe latency only. Service access, UDP and bandwidth are unverified.|プローブ遅延のみ。サービス接続・UDP・帯域は未確認。|Latence des sondes uniquement. Accès au service, UDP et débit non vérifiés.|Nur Prüflatenz. Dienstzugang, UDP und Bandbreite ungeprüft.|Solo latencia de sondeo. Acceso al servicio, UDP y ancho de banda sin verificar.|측정 지연만 반영합니다. 서비스, UDP, 대역폭은 미확인입니다.|زمن الفحص فقط. الوصول للخدمة وUDP وعرض النطاق غير مؤكدة.|केवल जाँच विलंब। सेवा, UDP और बैंडविड्थ सत्यापित नहीं हैं।|Только задержка проб. Сервис, UDP и пропускная способность не проверены.
游戏|遊戲|Gaming|ゲーム|Jeu|Spiele|Juegos|게임|ألعاب|गेम|Игры
视频|影片|Video|動画|Vidéo|Video|Vídeo|동영상|فيديو|वीडियो|Видео
本次总流量|本次總流量|Session total|今回の通信量|Total de la session|Sitzungsvolumen|Total de la sesión|세션 총사용량|إجمالي الجلسة|सत्र का कुल डेटा|Всего за сеанс
下载|下載|Download|ダウンロード|Téléchargement|Download|Descargas|다운로드|تنزيل|डाउनलोड|Загрузка
远程开发|遠端開發|Remote development|リモート開発|Développement distant|Remote-Entwicklung|Desarrollo remoto|원격 개발|تطوير عن بعد|दूरस्थ विकास|Удалённая разработка
    """.trimIndent().lineSequence().map { it.split('|') }.associateBy { it.first() }
}
