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
        for line in (translations + "\n" + connectionPresentationTranslations).split(separator: "\n") {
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
