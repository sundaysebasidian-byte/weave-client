package io.weave.client.ui

/** Static copy for the opt-in subscription policy and restore dialogs. */
internal fun subscriptionPolicyCopy(source: String, tag: String): String? {
    val row = subscriptionPolicyRows[source] ?: return null
    val i = when (tag.lowercase().substringBefore('-')) {
        "zh" -> if (tag.equals("zh-TW", true) || tag.contains("Hant", true)) 1 else return source
        "en" -> 2; "ja" -> 3; "fr" -> 4; "de" -> 5; "es" -> 6
        "ko" -> 7; "ar" -> 8; "hi" -> 9; "ru" -> 10; else -> return null
    }
    return row[i]
}

private val subscriptionPolicyRows by lazy {
    """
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
