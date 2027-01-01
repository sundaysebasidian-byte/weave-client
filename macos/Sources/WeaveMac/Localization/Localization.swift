import Foundation

/// Android's languages. Chinese source strings are the keys, as on Android.
enum WeaveLanguage: String, CaseIterable, Identifiable {
    case zhHans = "zh-CN"
    case zhHant = "zh-TW"
    case en, ja, fr, de, ko, ru, es, ar, hi

    var id: String { rawValue }

    var nativeName: String {
        switch self {
        case .zhHans: "简体中文"
        case .zhHant: "繁體中文"
        case .en: "English"
        case .ja: "日本語"
        case .fr: "Français"
        case .de: "Deutsch"
        case .ko: "한국어"
        case .ru: "Русский"
        case .es: "Español"
        case .ar: "العربية"
        case .hi: "हिन्दी"
        }
    }

    /// The best match for the system's preferred languages; English when none fits.
    static func system(_ preferred: [String]) -> WeaveLanguage {
        for tag in preferred {
            let lower = tag.lowercased()
            if lower.hasPrefix("zh") {
                return lower.contains("hant") || lower.contains("-tw") || lower.contains("-hk") ? .zhHant : .zhHans
            }
            if let match = allCases.first(where: { lower.hasPrefix($0.rawValue) }) { return match }
        }
        return .en
    }
}

enum Localization {
    /// Read by `L`; the root view rebuilds when it changes.
    nonisolated(unsafe) static var current = WeaveLanguage.zhHans

    /// The column order of `translations`.
    static let columns: [WeaveLanguage] = [.zhHant, .en, .ja, .fr, .de, .ko, .ru, .es, .ar, .hi]

    static let table: [String: [String]] = {
        var result: [String: [String]] = [:]
        for line in (translations + "\n" + connectionPresentationTranslations + "\n" + archiveAndRoutingTranslations + "\n" + presentationLifetimeTranslations).split(separator: "\n") {
            let fields = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
            if fields.count == columns.count + 1 { result[fields[0]] = Array(fields.dropFirst()) }
        }
        return result
    }()

    /// Copy without a translation, such as a message with details from the system, is shown as written.
    static func translate(_ key: String, to language: WeaveLanguage) -> String {
        guard language != .zhHans, let column = columns.firstIndex(of: language) else { return key }
        if let row = table[key] { return row[column] }
        // A message with a value after a colon, such as one naming the rejected entry.
        if let colon = key.firstIndex(of: "："), let row = table[String(key[...colon]) + "%@"] {
            return row[column].replacingOccurrences(of: "%@", with: String(key[key.index(after: colon)...]))
        }
        return key
    }
}

func L(_ key: String) -> String { Localization.translate(key, to: Localization.current) }

/// `%@` placeholders are filled in order.
func L(_ key: String, _ arguments: CustomStringConvertible...) -> String {
    L(key, arguments: arguments)
}

func L(_ key: String, arguments: [CustomStringConvertible]) -> String {
    var parts = L(key).components(separatedBy: "%@")
    var result = parts.removeFirst()
    for (index, part) in parts.enumerated() {
        result += (index < arguments.count ? arguments[index].description : "") + part
    }
    return result
}

// Exact additional rows for the shared connection presentation.
private let connectionPresentationTranslations = """
已连接 · 待验证	已連線 · 待驗證	Connected · unverified	接続済み · 未確認	Connecté · à vérifier	Verbunden · ungeprüft	연결됨 · 미확인	Подключено, не проверено	Conectado · sin verificar	متصل · غير متحقق	कनेक्टेड · असत्यापित
已连接 · 检测中	已連線 · 檢測中	Connected · checking	接続済み · 確認中	Connecté · vérification	Verbunden · Prüfung	연결됨 · 확인 중	Подключено, проверка	Conectado · comprobando	متصل · جارٍ التحقق	कनेक्टेड · जांच हो रही है
已连接 · 检测失败	已連線 · 檢測失敗	Connected · check failed	接続済み · 確認失敗	Connecté · échec du test	Verbunden · Test fehlgeschlagen	연결됨 · 확인 실패	Подключено, сбой проверки	Conectado · prueba fallida	متصل · فشل التحقق	कनेक्टेड · जांच विफल
出口尚未验证，可重新检测。	出口尚未驗證，可重新檢測。	Exit not verified. You can check again.	出口は未確認です。再確認できます。	Sortie non vérifiée. Relancez le test.	Ausgang ungeprüft. Erneut testen.	출구 미확인. 다시 확인할 수 있습니다.	Выход не проверен. Повторите проверку.	Salida sin verificar. Puedes comprobarla de nuevo.	لم يتم التحقق من المخرج. يمكنك إعادة الفحص.	एग्ज़िट सत्यापित नहीं है। फिर से जांच सकते हैं।
正在检测出口连通性。	正在檢測出口連通性。	Checking exit connectivity.	出口の接続性を確認中です。	Vérification de la sortie.	Ausgangsverbindung wird geprüft.	출구 연결을 확인 중입니다.	Проверяется доступность выхода.	Comprobando la conexión de salida.	جارٍ التحقق من اتصال المخرج.	एग्ज़िट कनेक्टिविटी की जांच हो रही है।
延迟检测失败，连接仍保持。可重新检测或切换节点。	延遲檢測失敗，連線仍維持。可重新檢測或切換節點。	Latency check failed; the connection is still active. Retry or choose another node.	遅延の確認に失敗しました。接続は維持されています。再確認するかノードを変更してください。	Échec du test de latence ; la connexion reste active. Retestez ou changez de nœud.	Latenztest fehlgeschlagen; die Verbindung bleibt bestehen. Erneut testen oder Knoten wechseln.	지연 확인 실패. 연결은 유지됩니다. 다시 확인하거나 노드를 변경하세요.	Сбой проверки задержки; подключение сохраняется. Повторите тест или смените узел.	Falló la prueba de latencia; la conexión sigue activa. Reintenta o cambia de nodo.	فشل اختبار زمن الاستجابة؛ الاتصال ما زال قائمًا. أعد المحاولة أو غيّر العقدة.	लेटेंसी जांच विफल; कनेक्शन सक्रिय है। दोबारा जांचें या नोड बदलें।
正在处理 TUN 服务	正在處理 TUN 服務	Working on the TUN service	TUN サービスを処理中	Traitement du service TUN	TUN-Dienst wird bearbeitet	TUN 서비스 처리 중	Обработка службы TUN	Procesando servicio TUN	جارٍ معالجة خدمة TUN	TUN सेवा पर काम हो रहा है
正在准备订阅	正在準備訂閱	Preparing subscriptions	購読を準備中	Préparation des abonnements	Abonnements werden vorbereitet	구독 준비 중	Подготовка подписок	Preparando suscripciones	جارٍ إعداد الاشتراكات	सदस्यताएं तैयार हो रही हैं
正在准备节点	正在準備節點	Preparing nodes	ノードを準備中	Préparation des nœuds	Knoten werden vorbereitet	노드 준비 중	Подготовка узлов	Preparando nodos	جارٍ إعداد العقد	नोड तैयार हो रहे हैं
"""

// Routing safety and traffic privacy, same eleven language columns.
private let archiveAndRoutingTranslations = """
空白日期没有记录，不代表零流量。	空白日期沒有記錄，不代表零流量。	Blank days have no records, not zero traffic.	空白の日は記録がなく、通信量がゼロという意味ではありません。	Les jours vides sont sans relevé, pas sans trafic.	Leere Tage sind nicht erfasst, nicht ohne Datenverkehr.	빈 날짜에는 기록이 없으며 트래픽이 0이라는 뜻은 아닙니다.	Пустой день означает отсутствие записи, а не трафика.	Los días vacíos no tienen registros, no tráfico cero.	الأيام الفارغة بلا سجلات، ولا تعني انعدام حركة المرور.	खाली दिनों में रिकॉर्ड नहीं हैं, इसका अर्थ शून्य ट्रैफ़िक नहीं है।
确定	確定	OK	OK	OK	OK	확인	ОК	Aceptar	موافق	ठीक है
策略组仍被引用，请先更换出口	策略組仍被引用，請先更換出口	Group is still referenced. Change its exits first.	グループは使用中です。先に経路を変更してください。	Le groupe est encore utilisé. Changez d’abord ses sorties.	Gruppe wird verwendet. Zuerst Ausgänge ändern.	그룹을 사용 중입니다. 먼저 출구를 변경하세요.	Группа ещё используется. Сначала измените выходы.	El grupo sigue en uso. Cambia primero sus salidas.	المجموعة قيد الاستخدام. غيّر المخارج أولاً.	समूह अभी उपयोग में है। पहले निकास बदलें।
不可用：%@	不可用：%@	Unavailable: %@	利用不可：%@	Indisponible : %@	Nicht verfügbar: %@	사용할 수 없음: %@	Недоступно: %@	No disponible: %@	غير متاح: %@	अनुपलब्ध: %@
固定节点不可用；选择新节点或第一个可用节点。	固定節點不可用；選擇新節點或第一個可用節點。	Pinned node is unavailable. Select another or the first available.	固定ノードは利用できません。別のノードまたは最初の利用可能なノードを選択してください。	Nœud fixé indisponible. Choisissez-en un autre ou le premier disponible.	Fester Knoten nicht verfügbar. Anderen oder ersten verfügbaren wählen.	고정 노드를 사용할 수 없습니다. 다른 노드 또는 첫 가용 노드를 선택하세요.	Закреплённый узел недоступен. Выберите другой или первый доступный.	Nodo fijado no disponible. Elige otro o el primero disponible.	العقدة المثبتة غير متاحة. اختر أخرى أو أول عقدة متاحة.	पिन किया गया नोड अनुपलब्ध है। दूसरा या पहला उपलब्ध नोड चुनें।
最近 90 个记录日	最近 90 個記錄日	Last 90 recorded days	直近90記録日	90 derniers jours enregistrés	Letzte 90 erfasste Tage	최근 90개 기록일	Последние 90 дней с записями	Últimos 90 días registrados	آخر 90 يوم تسجيل	अंतिम 90 रिकॉर्ड किए गए दिन
最近 7 天	最近 7 天	Last 7 days	直近7日間	7 derniers jours	Letzte 7 Tage	최근 7일	Последние 7 дней	Últimos 7 días	آخر 7 أيام	पिछले 7 दिन
最近 90 天	最近 90 天	Last 90 days	直近90日間	90 derniers jours	Letzte 90 Tage	최근 90일	Последние 90 дней	Últimos 90 días	آخر 90 يوماً	पिछले 90 दिन
最近 366 天	最近 366 天	Last 366 days	直近366日間	366 derniers jours	Letzte 366 Tage	최근 366일	Последние 366 дней	Últimos 366 días	آخر 366 يوماً	पिछले 366 दिन
暂停流量记录	暫停流量記錄	Pause traffic history	通信履歴を一時停止	Mettre l’historique en pause	Verkehrsverlauf pausieren	트래픽 기록 일시정지	Приостановить историю трафика	Pausar el historial de tráfico	إيقاف سجل حركة المرور مؤقتاً	ट्रैफ़िक इतिहास रोकें
记录与隐私	記錄與隱私	History and privacy	履歴とプライバシー	Historique et confidentialité	Verlauf und Datenschutz	기록 및 개인정보 보호	История и конфиденциальность	Historial y privacidad	السجل والخصوصية	इतिहास और गोपनीयता
流量记录保留期限	流量記錄保留期限	Traffic history retention	通信履歴の保存期間	Durée de conservation du trafic	Speicherdauer des Verkehrsverlaufs	트래픽 기록 보존 기간	Срок хранения истории трафика	Retención del historial de tráfico	مدة الاحتفاظ بسجل حركة المرور	ट्रैफ़िक इतिहास रखने की अवधि
仅保存在本机；应用和出口排行是采样估计。	僅保存在本機；應用和出口排行是採樣估計。	Stored only on this Mac. App and exit rankings are sampled estimates.	このMacにのみ保存します。アプリと出口の順位はサンプルによる推定です。	Stocké uniquement sur ce Mac. Les classements sont estimés par échantillonnage.	Nur auf diesem Mac gespeichert. App- und Ausgangsrangfolgen sind Stichprobenschätzungen.	이 Mac에만 저장됩니다. 앱 및 출구 순위는 표본 추정치입니다.	Хранится только на этом Mac. Рейтинги приложений и выходов приблизительны.	Solo en este Mac. Las clasificaciones son estimaciones por muestreo.	يُحفظ على هذا Mac فقط. ترتيبات التطبيقات والمخارج تقديرات بالعينة.	केवल इस Mac पर संग्रहीत। ऐप और निकास रैंकिंग नमूना अनुमान हैं।
已暂停新记录；原记录保留，不影响连接。	已暫停新記錄；原記錄保留，不影響連線。	New history is paused. Existing data stays; connections are unaffected.	新しい履歴を停止しました。既存の記録と接続には影響しません。	Nouvel historique suspendu. Les données restent, la connexion continue.	Neue Aufzeichnung pausiert. Bestehende Daten und Verbindung bleiben erhalten.	새 기록을 일시정지했습니다. 기존 기록과 연결은 유지됩니다.	Новые записи приостановлены. История и соединение сохраняются.	Nuevos registros pausados. Se mantienen los datos y la conexión.	تم إيقاف السجل الجديد. البيانات السابقة والاتصال دون تغيير.	नया इतिहास रुका है। पुराने डेटा और कनेक्शन सुरक्षित हैं।
缩短保留期限将删除更早记录。	縮短保留期限將刪除更早記錄。	A shorter retention window will delete older records.	保存期間を短縮すると古い履歴が削除されます。	Une conservation plus courte supprimera les anciennes données.	Ein kürzerer Zeitraum löscht ältere Aufzeichnungen.	보존 기간을 줄이면 오래된 기록이 삭제됩니다.	Сокращение срока хранения удалит старые записи.	Un plazo menor eliminará los registros antiguos.	تقليل مدة الاحتفاظ سيحذف السجلات الأقدم.	कम अवधारण अवधि पुराने रिकॉर्ड मिटा देगी।
导出失败	匯出失敗	Export failed	エクスポートに失敗しました	Échec de l’exportation	Export fehlgeschlagen	내보내기 실패	Сбой экспорта	Error de exportación	فشل التصدير	निर्यात विफल
最近 30 天没有记录	最近 30 天沒有記錄	No history in the last 30 days	直近30日間の履歴はありません	Aucun historique ces 30 derniers jours	Kein Verlauf der letzten 30 Tage	최근 30일간의 기록 없음	Нет записей за последние 30 дней	Sin historial en los últimos 30 días	لا سجل في آخر 30 يوماً	पिछले 30 दिनों में कोई इतिहास नहीं
"""

private let presentationLifetimeTranslations = """
请结束编辑或退出全屏，再进入精简模式。	請結束編輯或退出全螢幕，再進入精簡模式。	Finish editing or exit full screen before entering compact mode.	編集を終了するか全画面表示を解除してから、コンパクトモードに切り替えてください。	Terminez vos modifications ou quittez le plein écran avant d’activer le mode compact.	Bearbeitung abschließen oder Vollbild verlassen, bevor der Kompaktmodus aktiviert wird.	편집을 마치거나 전체 화면을 닫은 뒤 간소화 모드로 전환하세요.	Завершите редактирование или выйдите из полноэкранного режима перед включением компактного режима.	Termina de editar o sal de pantalla completa antes de activar el modo compacto.	أنه التحرير أو اخرج من ملء الشاشة قبل تفعيل الوضع المدمج.	संक्षिप्त मोड चालू करने से पहले संपादन पूरा करें या पूर्ण स्क्रीन से बाहर निकलें।
精简模式	精簡模式	Compact mode	コンパクトモード	Mode compact	Kompaktmodus	간소화 모드	Компактный режим	Modo compacto	الوضع المدمج	संक्षिप्त मोड
进入精简模式	進入精簡模式	Enter compact mode	コンパクトモードに切替	Activer le mode compact	Kompaktmodus aktivieren	간소화 모드로 전환	Включить компактный режим	Activar modo compacto	تفعيل الوضع المدمج	संक्षिप्त मोड चालू करें
释放主界面，保持连接；请先保存正在编辑的内容	釋放主介面，保持連線；請先儲存正在編輯的內容	Release the main interface and keep the connection. Save any edits first.	メイン画面を解放し、接続は維持します。編集内容を先に保存してください。	Libérer l’interface principale et maintenir la connexion. Enregistrez d’abord vos modifications.	Hauptoberfläche freigeben, Verbindung beibehalten. Änderungen zuerst speichern.	메인 화면을 해제하고 연결을 유지합니다. 변경 사항을 먼저 저장하세요.	Закрыть основной интерфейс, сохранив соединение. Сначала сохраните изменения.	Liberar la interfaz principal sin desconectar. Guarda primero los cambios.	تحرير الواجهة الرئيسية مع إبقاء الاتصال. احفظ تعديلاتك أولاً.	मुख्य इंटरफ़ेस मुक्त करें, कनेक्शन बनाए रखें। पहले बदलाव सहेजें।
窗口	視窗	Window	ウインドウ	Fenêtre	Fenster	윈도우	Окно	Ventana	نافذة	विंडो
撤销	還原	Undo	取り消す	Annuler	Widerrufen	실행 취소	Отменить	Deshacer	تراجع	पूर्ववत करें
重做	重做	Redo	やり直す	Rétablir	Wiederholen	다시 실행	Повторить	Rehacer	إعادة	फिर से करें
剪切	剪下	Cut	カット	Couper	Ausschneiden	잘라내기	Вырезать	Cortar	قص	काटें
复制	複製	Copy	コピー	Copier	Kopieren	복사	Копировать	Copiar	نسخ	कॉपी करें
粘贴	貼上	Paste	ペースト	Coller	Einsetzen	붙여넣기	Вставить	Pegar	لصق	चिपकाएँ
全选	全選	Select All	すべてを選択	Tout sélectionner	Alles auswählen	모두 선택	Выбрать всё	Seleccionar todo	تحديد الكل	सभी चुनें
隐藏	隱藏	Hide	隠す	Masquer	Ausblenden	가리기	Скрыть	Ocultar	إخفاء	छिपाएँ
隐藏其他应用	隱藏其他應用程式	Hide Others	ほかを隠す	Masquer les autres	Andere ausblenden	기타 가리기	Скрыть остальные	Ocultar otras	إخفاء الأخرى	अन्य छिपाएँ
显示全部	顯示全部	Show All	すべてを表示	Tout afficher	Alle einblenden	모두 보기	Показать все	Mostrar todo	إظهار الكل	सभी दिखाएँ
最小化	最小化	Minimize	しまう	Réduire	Minimieren	최소화	Свернуть	Minimizar	تصغير	छोटा करें
"""
