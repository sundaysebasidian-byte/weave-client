package io.weave.client.ui

/** Static copy for the opt-in subscription policy and restore dialogs. */
internal fun subscriptionPolicyCopy(source: String, tag: String): String? =
    subscriptionPolicyRows.reviewTranslation(source, tag)

// These are literal provider markers, independent of the interface language.
private val commonHiddenWords = listOf(
    "剩余流量", "套餐到期", "官网", "到期", "流量重置", "剩餘流量", "官網", "流量重設",
    "traffic", "expire", "expiry", "website", "data left", "流量残り", "残り通信量", "有効期限", "公式サイト",
    "données restantes", "expiration", "site officiel", "Restvolumen", "läuft ab", "datos restantes",
    "caduca", "sitio web", "남은 데이터", "만료", "공식 사이트", "البيانات المتبقية", "تاريخ الانتهاء",
    "शेष डेटा", "समाप्ति", "остаток трафика", "истекает", "официальный сайт",
)

internal fun matchingHiddenWords(names: List<String>, checkActive: () -> Unit = {}): List<String> =
    commonHiddenWords.filter { word ->
        checkActive()
        names.any { it.contains(word, ignoreCase = true) }
    }

private val subscriptionPolicyRows by lazy {
    """
订阅压缩内容无效|訂閱壓縮內容無效|Invalid compressed subscription data|購読の圧縮データが無効です|Les données compressées de l’abonnement sont invalides|Die komprimierten Abonnementdaten sind ungültig|Los datos comprimidos de la suscripción no son válidos|압축된 구독 데이터가 올바르지 않습니다|بيانات الاشتراك المضغوطة غير صالحة|सदस्यता का संपीड़ित डेटा अमान्य है|Сжатые данные подписки недействительны
OpenVPN 内嵌配置缺少结束标签|OpenVPN 內嵌設定缺少結束標籤|The embedded OpenVPN configuration is missing a closing tag|OpenVPN の埋め込み設定に終了タグがありません|Il manque une balise de fermeture dans la configuration OpenVPN intégrée|In der eingebetteten OpenVPN-Konfiguration fehlt ein End-Tag|Falta una etiqueta de cierre en la configuración OpenVPN incrustada|OpenVPN 내장 구성에 닫는 태그가 없습니다|يفتقد إعداد OpenVPN المضمّن وسم إغلاق|एम्बेड किए गए OpenVPN कॉन्फ़िगरेशन में समापन टैग नहीं है|Во встроенной конфигурации OpenVPN отсутствует закрывающий тег
订阅已删除|訂閱已刪除|Subscription deleted|購読を削除しました|Abonnement supprimé|Abo gelöscht|Suscripción eliminada|구독 삭제됨|تم حذف الاشتراك|सदस्यता हटाई गई|Подписка удалена
重置设置|重設設定|Reset settings|設定をリセット|Réinitialiser les réglages|Einstellungen zurücksetzen|Restablecer ajustes|설정 초기화|إعادة ضبط الإعدادات|सेटिंग रीसेट करें|Сбросить настройки
订阅设置|訂閱設定|Subscription settings|購読設定|Réglages de l’abonnement|Abo-Einstellungen|Ajustes de suscripción|구독 설정|إعدادات الاشتراك|सदस्यता सेटिंग|Настройки подписки
跟随服务商建议|依服務商建議|Use provider interval|プロバイダの推奨間隔|Intervalle du fournisseur|Anbieterempfehlung|Intervalo del proveedor|제공업체 권장 주기|حسب توصية المزوّد|प्रदाता के सुझाव के अनुसार|По рекомендации провайдера
从不|永不|Never|しない|Jamais|Nie|Nunca|안 함|أبدًا|कभी नहीं|Никогда
失败后走代理重试|失敗後透過代理重試|Retry via proxy on failure|失敗時にプロキシ経由で再試行|Réessayer via le proxy en cas d’échec|Bei Fehler über Proxy wiederholen|Reintentar por proxy si falla|실패 시 프록시로 재시도|إعادة المحاولة عبر الوكيل عند الفشل|विफल होने पर प्रॉक्सी से फिर कोशिश करें|При сбое повторить через прокси
节点服务商可见订阅域名|節點服務商可見訂閱網域|The proxy provider can see the subscription domain.|ノード事業者に購読ドメインが見えます|Le fournisseur du proxy voit le domaine de l’abonnement.|Der Proxyanbieter sieht die Abo-Domain.|El proveedor del proxy ve el dominio de la suscripción.|프록시 제공업체가 구독 도메인을 볼 수 있습니다|يمكن لمزوّد الوكيل رؤية نطاق الاشتراك|प्रॉक्सी प्रदाता सदस्यता का डोमेन देख सकता है|Провайдер прокси видит домен подписки
走代理重试|透過代理重試|Retry via proxy|プロキシ経由で再試行|Réessayer via le proxy|Über Proxy wiederholen|Reintentar por proxy|프록시로 재시도|إعادة المحاولة عبر الوكيل|प्रॉक्सी से फिर कोशिश करें|Повторить через прокси
请先连接 VPN|請先連線 VPN|Connect to the VPN first|先に VPN に接続してください|Connectez d’abord le VPN|Zuerst VPN verbinden|Conecta primero la VPN|먼저 VPN에 연결하세요|اتصل أولًا بشبكة VPN|पहले VPN से कनेक्ट करें|Сначала подключите VPN
User-Agent 格式无效|User-Agent 格式無效|Use up to 256 printable ASCII characters|印刷可能な ASCII 文字で 256 文字以内|256 caractères ASCII imprimables maximum|Bis zu 256 druckbare ASCII-Zeichen|Máximo 256 caracteres ASCII imprimibles|인쇄 가능한 ASCII 문자 256자 이하|حتى 256 محرف ASCII قابل للطباعة|अधिकतम 256 प्रिंट करने योग्य ASCII वर्ण|До 256 печатных символов ASCII
隐藏关键词|隱藏關鍵字|Hide nodes containing|非表示にするキーワード|Mots à masquer|Knoten mit diesen Wörtern ausblenden|Ocultar nodos que contengan|숨길 키워드|كلمات لإخفاء العقد|इन शब्दों वाले नोड छिपाएँ|Скрыть узлы со словами
用逗号或换行分隔|用逗號或換行分隔|Separate with commas or new lines|カンマまたは改行で区切る|Séparer par des virgules ou des sauts de ligne|Mit Komma oder Zeilenumbruch trennen|Separa con comas o saltos de línea|쉼표 또는 줄바꿈으로 구분|افصل بفواصل أو أسطر جديدة|कॉमा या नई लाइन से अलग करें|Через запятую или с новой строки
最多 24 个词，每个不超过 48 个字符|最多 24 個詞，每個不超過 48 個字元|Up to 24 words, 48 characters each|最大24語、各48文字まで|24 mots de 48 caractères maximum|Bis zu 24 Wörter mit je 48 Zeichen|Hasta 24 palabras de 48 caracteres|단어 24개까지, 각 48자 이하|24 كلمة بحد أقصى، 48 حرفًا لكل كلمة|अधिकतम 24 शब्द, हर शब्द में 48 वर्ण तक|До 24 слов по 48 символов
剩余流量|剩餘流量|Data left|残り通信量|Données restantes|Restvolumen|Datos restantes|남은 데이터|البيانات المتبقية|शेष डेटा|Остаток трафика
官网|官網|Website|公式サイト|Site officiel|Website|Sitio web|공식 사이트|الموقع الرسمي|वेबसाइट|Сайт
退回上一版|回復上一版|Revert to previous version|前のバージョンに戻す|Revenir à la version précédente|Vorherige Version wiederherstellen|Volver a la versión anterior|이전 버전으로 되돌리기|العودة إلى الإصدار السابق|पिछले संस्करण पर लौटें|Вернуть предыдущую версию
删除后可在 10 秒内撤销|刪除後可在 10 秒內復原|You can undo deletion for 10 seconds.|削除後10秒以内は元に戻せます|Annulation possible pendant 10 secondes.|Löschen lässt sich 10 Sekunden lang rückgängig machen.|Puedes deshacerlo durante 10 segundos.|삭제 후 10초 동안 취소할 수 있습니다|يمكن التراجع عن الحذف خلال 10 ثوانٍ|10 सेकंड के भीतर हटाना पूर्ववत कर सकते हैं|Удаление можно отменить в течение 10 секунд
无法撤销删除|無法復原刪除|Could not undo deletion|削除を取り消せません|Annulation impossible|Löschen konnte nicht rückgängig gemacht werden|No se pudo deshacer la eliminación|삭제를 취소할 수 없습니다|تعذر التراجع عن الحذف|हटाना पूर्ववत नहीं हो सका|Не удалось отменить удаление
总余量|總剩餘量|Total remaining|合計残量|Total restant|Insgesamt übrig|Saldo total|총 잔여량|إجمالي المتبقي|कुल शेष|Всего осталось
最近到期|最近到期|Earliest expiry|最も早い有効期限|Première échéance|Frühester Ablauf|Primer vencimiento|가장 빠른 만료일|أقرب انتهاء|निकटतम समाप्ति|Ближайший срок
订阅排序|訂閱排序|Reorder subscriptions|購読を並べ替え|Réordonner les abonnements|Abos sortieren|Ordenar suscripciones|구독 순서 변경|ترتيب الاشتراكات|सदस्यताओं का क्रम बदलें|Порядок подписок
拖动排序|拖曳排序|Drag to reorder|ドラッグして並べ替え|Faire glisser pour réordonner|Zum Sortieren ziehen|Arrastra para ordenar|드래그하여 순서 변경|اسحب لإعادة الترتيب|क्रम बदलने के लिए खींचें|Перетащите для сортировки
手动输入|手動輸入|Manual input|手動入力|Saisie manuelle|Manuelle Eingabe|Entrada manual|직접 입력|إدخال يدوي|मैन्युअल इनपुट|Ручной ввод
来源未知|來源未知|Unknown source|提供元不明|Source inconnue|Unbekannte Quelle|Origen desconocido|알 수 없는 출처|مصدر غير معروف|अज्ञात स्रोत|Неизвестный источник
链接中有全角符号，请检查冒号、斜杠等是否为半角。|連結中有全形符號，請檢查冒號、斜線等是否為半形。|Check for full-width punctuation. Use a standard colon and slashes in the link.|リンクに全角記号があります。コロンやスラッシュは半角で入力してください。|Vérifiez les signes pleine chasse du lien. Utilisez les deux-points et barres obliques standard.|Prüfe Zeichen in voller Breite. Verwende normale Doppelpunkte und Schrägstriche im Link.|Revisa los signos de ancho completo. Usa dos puntos y barras normales en el enlace.|링크에 전각 기호가 있습니다. 콜론과 슬래시는 반각으로 입력하세요.|تحقّق من علامات الترقيم ذات العرض الكامل. استخدم النقطتين والشرطات المائلة العادية في الرابط.|लिंक में चौड़े विराम चिह्न हैं। सामान्य कोलन और स्लैश का उपयोग करें।|Проверьте полноширинные знаки в ссылке. Используйте обычное двоеточие и косые черты.
连接后可查看实时连接。|連線後可查看即時連線。|Connect to view live connections.|接続するとリアルタイム接続を確認できます。|Connectez-vous pour voir les connexions en direct.|Verbinde dich, um Live-Verbindungen zu sehen.|Conéctate para ver las conexiones en tiempo real.|연결하면 실시간 연결을 볼 수 있습니다.|اتصل لعرض الاتصالات المباشرة.|लाइव कनेक्शन देखने के लिए कनेक्ट करें।|Подключитесь, чтобы видеть соединения в реальном времени.
此订阅的更新周期|此訂閱的更新週期|Refresh interval for this subscription|この購読の更新間隔|Intervalle de cet abonnement|Intervall für dieses Abo|Intervalo de esta suscripción|이 구독의 갱신 주기|فترة تحديث هذا الاشتراك|इस सदस्यता की अपडेट अवधि|Интервал обновления подписки
全局关闭时不会自动更新。服务商建议仅供参考，Android 可因网络或电量延后更新。|關閉全域更新時不會自動更新。服務商建議僅供參考，Android 可能因網路或電量延後更新。|Turning off global auto-refresh stops scheduled updates. Provider intervals are advisory. Android may wait for network or battery conditions.|全体の自動更新をオフにすると定期更新は停止します。プロバイダの推奨間隔は目安です。通信や電池の状態により Android が更新を遅らせることがあります。|Si l’actualisation globale est désactivée, les mises à jour automatiques s’arrêtent. L’intervalle du fournisseur est indicatif. Android peut attendre de meilleures conditions de réseau ou de batterie.|Ohne globale Automatik sind geplante Updates aus. Anbieterintervalle sind Empfehlungen. Android kann je nach Netzwerk oder Akkustand später aktualisieren.|Al desactivar la actualización global, se detienen las actualizaciones automáticas. El intervalo del proveedor es orientativo. Android puede esperar según la red o la batería.|전체 자동 갱신을 끄면 예약 갱신이 중지됩니다. 제공업체의 주기는 참고용입니다. Android가 네트워크나 배터리 상태에 따라 갱신을 늦출 수 있습니다.|يتوقف التحديث المجدول عند إيقاف التحديث التلقائي العام. فترة المزوّد استرشادية، وقد يؤخر Android التحديث حسب الشبكة أو البطارية.|सामान्य ऑटो-अपडेट बंद करने पर नियत अपडेट रुक जाते हैं। प्रदाता का अंतराल सिर्फ़ सुझाव है। Android नेटवर्क या बैटरी के कारण अपडेट टाल सकता है।|При отключении общего автообновления обновления по расписанию прекращаются. Интервал поставщика носит рекомендательный характер. Android может отложить обновление из-за сети или заряда батареи.
无法读取此订阅设置|無法讀取此訂閱設定|Could not read subscription settings|購読設定を読み込めません|Lecture des réglages impossible|Abo-Einstellungen nicht lesbar|No se pueden leer los ajustes|구독 설정을 읽을 수 없음|تعذرت قراءة إعدادات الاشتراك|सदस्यता की सेटिंग नहीं पढ़ी जा सकी|Не удалось прочитать настройки подписки
保存失败，请重新打开|儲存失敗，請重新開啟|Could not save. Reopen and try again.|保存できません。開き直してください。|Échec de l’enregistrement. Rouvrez cette fenêtre.|Speichern fehlgeschlagen. Bitte neu öffnen.|No se pudo guardar. Abre de nuevo.|저장하지 못했습니다. 다시 여세요.|تعذر الحفظ. أعد الفتح.|सहेजा नहीं गया। फिर खोलें।|Не удалось сохранить. Откройте ещё раз.
Android 未能应用已保存的更新计划。|Android 未能套用已儲存的更新計畫。|Android could not apply the saved update schedule.|Android は保存済みの更新スケジュールを適用できませんでした。|Android n’a pas pu appliquer le calendrier de mise à jour enregistré.|Android konnte den gespeicherten Updateplan nicht anwenden.|Android no pudo aplicar la programación de actualizaciones guardada.|Android가 저장된 갱신 일정을 적용하지 못했습니다.|تعذّر على Android تطبيق جدول التحديث المحفوظ.|Android सहेजी गई अपडेट अनुसूची लागू नहीं कर सका।|Android не смог применить сохранённое расписание обновлений.
重试安排|重試排程|Retry scheduling|予約を再試行|Réessayer la planification|Planung erneut versuchen|Reintentar programación|예약 다시 시도|إعادة محاولة الجدولة|शेड्यूल फिर से लगाएँ|Повторить планирование
跟随全局|跟隨全域|Use global interval|全体設定に従う|Intervalle global|Globales Intervall|Usar intervalo global|전체 설정 따르기|استخدام الفترة العامة|सामान्य अवधि अपनाएँ|Общий интервал
7 天|7 天|7 days|7 日|7 jours|7 Tage|7 días|7일|٧ أيام|7 दिन|7 дней
本地恢复点|本機還原點|Local restore point|ローカル復元ポイント|Point de restauration local|Lokaler Wiederherstellungspunkt|Punto de restauración local|로컬 복원 지점|نقطة استعادة محلية|स्थानीय बहाली बिंदु|Локальная точка восстановления
正在读取|正在讀取|Loading|読み込み中|Chargement|Wird geladen|Cargando|불러오는 중|جار التحميل|लोड हो रहा है|Загрузка
未保存恢复点|尚未儲存還原點|No restore point saved|復元ポイントはありません|Aucun point enregistré|Kein Wiederherstellungspunkt|Sin punto de restauración|저장된 복원 지점 없음|لا توجد نقطة استعادة|कोई बहाली बिंदु नहीं|Нет точки восстановления
当前版本已保存|目前版本已儲存|Current version saved|現在の版を保存済み|Version actuelle enregistrée|Aktuelle Version gespeichert|Versión actual guardada|현재 버전 저장됨|حُفظ الإصدار الحالي|वर्तमान संस्करण सहेजा गया|Текущая версия сохранена
保存当前版本|儲存目前版本|Save current version|現在の版を保存|Enregistrer la version actuelle|Aktuelle Version sichern|Guardar versión actual|현재 버전 저장|حفظ الإصدار الحالي|वर्तमान संस्करण सहेजें|Сохранить текущую версию
预览恢复差异|預覽還原差異|Preview restore changes|復元内容を確認|Aperçu des différences|Änderungen bei Wiederherstellung|Ver cambios de restauración|복원 전 변경 확인|معاينة تغييرات الاستعادة|बहाली के बदलाव देखें|Сравнить перед восстановлением
清除恢复点|清除還原點|Clear restore point|復元ポイントを削除|Effacer le point|Wiederherstellungspunkt löschen|Borrar punto de restauración|복원 지점 지우기|مسح نقطة الاستعادة|बहाली बिंदु हटाएँ|Удалить точку восстановления
无法读取恢复点|無法讀取還原點|Could not read restore point|復元ポイントを読み込めません|Lecture du point impossible|Wiederherstellungspunkt nicht lesbar|No se puede leer el punto|복원 지점을 읽을 수 없음|تعذرت قراءة نقطة الاستعادة|बहाली बिंदु नहीं पढ़ा जा सका|Не удалось прочитать точку восстановления
订阅可能已变化，请重新打开|訂閱可能已變更，請重新開啟|Subscription may have changed. Reopen this view.|購読が変わった可能性があります。開き直してください。|L’abonnement a pu changer. Rouvrez cette vue.|Das Abo wurde möglicherweise geändert. Bitte neu öffnen.|Puede haber cambiado la suscripción. Abre de nuevo.|구독이 바뀌었을 수 있습니다. 다시 여세요.|ربما تغير الاشتراك. أعد الفتح.|सदस्यता बदल गई होगी। फिर खोलें।|Подписка могла измениться. Откройте ещё раз.
自动更新时提醒流量和到期|自動更新時提醒流量及到期|Notify about quota and expiry on scheduled checks|自動更新時に残量と期限を通知|Alerter sur le quota et l’échéance lors des vérifications|Bei geplanten Prüfungen zu Volumen und Ablauf benachrichtigen|Avisar de cuota y caducidad durante las comprobaciones|자동 갱신 시 잔여량과 만료 알림|تنبيه بالحصة والصلاحية عند التحقق الدوري|नियत जाँच पर डेटा और समाप्ति की सूचना|Уведомлять о трафике и сроке при плановой проверке
恢复点含同名节点，无法安全恢复节点引用|復原點含同名節點，無法安全復原節點參照|This checkpoint contains duplicate node names. Restoring their references would be unsafe.|復元点に同名のノードがあるため、参照を安全に復元できません。|Ce point contient des nœuds de même nom. Leurs références ne peuvent pas être restaurées sans risque.|Der Wiederherstellungspunkt enthält gleichnamige Knoten. Ihre Verweise lassen sich nicht sicher wiederherstellen.|El punto contiene nodos con el mismo nombre. No es seguro restaurar sus referencias.|이 복원 지점에는 이름이 같은 노드가 있어 참조를 안전하게 복원할 수 없습니다.|تحتوي نقطة الاستعادة على عقد تحمل الاسم نفسه، لذا لا يمكن استعادة مراجعها بأمان.|इस पुनर्स्थापना बिंदु में समान नाम वाले नोड हैं। उनके संदर्भ सुरक्षित रूप से बहाल नहीं किए जा सकते।|Точка восстановления содержит узлы с одинаковыми именами. Безопасно восстановить их ссылки нельзя.
    """.trimIndent().lineSequence().map { it.split('|') }.associateBy { it.first() }
}
