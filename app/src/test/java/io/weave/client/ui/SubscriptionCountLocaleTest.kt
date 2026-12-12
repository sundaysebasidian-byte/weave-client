package io.weave.client.ui

import io.weave.client.domain.WeaveLanguage
import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionCountLocaleTest {
    private fun fr(source: String) = localizeWeaveText(source, WeaveLanguage.FRENCH)
    private fun de(source: String) = localizeWeaveText(source, WeaveLanguage.GERMAN)

    @Test fun listAndFilteredCountsUseTheTotalAndEachLanguagesOwnZeroForm() {
        for (n in 0..2) {
            val frNoun = listOf("abonnement", "abonnement", "abonnements")[n]
            val deNoun = listOf("Abonnements", "Abonnement", "Abonnements")[n]
            assertEquals("$n $frNoun", fr("$n 个订阅"))
            assertEquals("$n $deNoun", de("$n 个订阅"))
            for (shown in 0..n) {
                assertEquals("Affichage : $shown sur $n $frNoun", fr("显示 $shown / $n 个订阅"))
                assertEquals("$shown von $n $deNoun angezeigt", de("显示 $shown / $n 个订阅"))
            }
            assertEquals("Connecté · $n $frNoun", fr("已连接 · $n 个订阅"))
            assertEquals("Verbunden · $n $deNoun", de("已连接 · $n 个订阅"))
        }
    }

    @Test fun nodeCountsAgreeInTotalsDetailsAndDeletionWithoutRewritingNames() {
        val name = "Provider Abo(s) 1 nœuds %d"
        for (n in 0..2) {
            val noun = listOf("nœud", "nœud", "nœuds")[n]
            val saved = listOf("chiffré", "chiffré", "chiffrés")[n]
            assertEquals("$n $noun", fr("$n 个节点"))
            assertEquals("$n $noun au total", fr("共 $n 个节点"))
            assertEquals("Choisir automatiquement parmi $n $noun", fr("从 $n 个节点中自动选择"))
            assertEquals("$n $noun · $saved localement", fr("$n 个节点 · 本地加密保存"))
            assertEquals("$n Knoten", de("$n 个节点"))
            assertEquals("$n Knoten insgesamt", de("共 $n 个节点"))
            assertEquals("$n Knoten · lokal verschlüsselt", de("$n 个节点 · 本地加密保存"))
            val deletion = "将永久删除「$name」、加密订阅地址和 $n 个节点。"
            assertEquals("« $name », l’URL chiffrée et $n $noun seront supprimés définitivement.", fr(deletion))
            assertEquals("„$name“, die verschlüsselte Abo-URL und $n Knoten werden dauerhaft gelöscht.", de(deletion))
        }
    }

    @Test fun importActionsAndAdjectivesAgreeWithTheSelection() {
        for (n in 0..2) {
            val frSelected = listOf("abonnement sélectionné", "abonnement sélectionné", "abonnements sélectionnés")[n]
            val frNoun = listOf("abonnement", "abonnement", "abonnements")[n]
            val deNoun = listOf("Abos", "Abo", "Abos")[n]
            val deSelected = listOf("ausgewählte", "ausgewähltes", "ausgewählte")[n]
            assertEquals("Prévisualiser $n $frSelected", fr("预览所选 $n 个订阅"))
            assertEquals("Exporter $n $frSelected", fr("导出所选 $n 个订阅"))
            assertEquals("Importer $n $frNoun", fr("确认导入 $n 个订阅"))
            assertEquals("$n $frNoun à importer", fr("将导入 $n 个订阅"))
            assertEquals("$n $frNoun " + if (n == 2) "importés" else "importé", fr("已导入 $n 个订阅"))
            assertEquals("$n $deSelected $deNoun prüfen", de("预览所选 $n 个订阅"))
            assertEquals("$n $deNoun importieren", de("确认导入 $n 个订阅"))
            assertEquals("$n $deNoun zum Import", de("将导入 $n 个订阅"))
            assertEquals("$n $deNoun importiert", de("已导入 $n 个订阅"))
        }
        assertEquals("1 client compatible détecté", fr("检测到 1 个兼容客户端"))
        assertEquals("1 kompatibler Client erkannt", de("检测到 1 个兼容客户端"))
        assertEquals("1 ausgewähltes Abonnement exportieren", de("导出所选 1 个订阅"))
    }
}
