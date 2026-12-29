package io.weave.client.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.policy.PolicyModuleReview
import io.weave.client.policy.PolicyPackCodec
import io.weave.client.policy.PolicyPackStore
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRouteRuleStore
import io.weave.client.routing.LocalRouteRuleValidator
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType
import io.weave.client.routing.RemoteRuleSetStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Traffic-rule features that only need "hot-reload a running tunnel": offline policy packs,
 * local domain/IP rules and remote rule sets. Split from AppViewModel so each concern has its
 * own state holder; status messages reach the shared snackbar through [StatusBus].
 */
class RoutingRulesViewModel(application: Application) : AndroidViewModel(application) {
    private val policyPackStore by lazy { PolicyPackStore(application) }
    private val localRouteRuleStore by lazy { LocalRouteRuleStore(application) }
    private val ruleSetStore by lazy { RemoteRuleSetStore(application) }

    private val mutablePolicyPackState = MutableStateFlow(PolicyPackState())
    val policyPackState = mutablePolicyPackState.asStateFlow()
    private var policyImportEpoch = 0L
    private val stagedPolicyImport = MutableStateFlow<PolicyModuleReview?>(null)
    internal val policyImportReview = stagedPolicyImport.asStateFlow()

    fun discardPolicyImport() {
        policyImportEpoch++
        stagedPolicyImport.value = null
    }

    fun confirmPolicyImport() {
        val review = stagedPolicyImport.value ?: return
        if (mutablePolicyPackState.value.running) return
        discardPolicyImport()
        mutatePolicyPack("策略包已导入", "策略包导入失败", "策略包状态已变更，正在安全更新运行配置") {
            policyPackStore.applyImport(review)
        }
    }
    private val policyPackReload = PolicyPackReload(mutablePolicyPackState, viewModelScope) {
        withContext(Dispatchers.IO) { probeSafely { policyPackStore.list() }.getOrNull() }
    }

    private val mutableLocalRouteRuleState = MutableStateFlow(LocalRouteRuleState())
    val localRouteRuleState = mutableLocalRouteRuleState.asStateFlow()
    private val localRuleSnapshotOrder = LocalRuleSnapshotOrder()
    private val mutableUndo = MutableStateFlow<LocalRouteRule?>(null)
    internal val undoDisabledRule = mutableUndo.asStateFlow()

    private val localRuleMutations = Mutex()

    private val mutableRuleSetState = MutableStateFlow(RuleSetState())
    val ruleSetState = mutableRuleSetState.asStateFlow()
    private val ruleSetSnapshotOrder = LocalRuleSnapshotOrder()
    private val ruleSetMutations = Mutex()

    init {
        reload()
        // A backup restore replaces these stores underneath us.
        viewModelScope.launch { LocalDataEvents.revision.drop(1).collect { discardPolicyImport(); reload() } }
        viewModelScope.launch { io.weave.client.routing.SignedRuleUpdateScheduler.revision.drop(1).collect { loadRuleSets() } }
    }

    private fun reload() {
        mutableUndo.value = null
        policyPackReload.request()
        loadRuleSets()
        viewModelScope.launch {
            val localRuleRead = localRuleSnapshotOrder.beginRead()
            withContext(Dispatchers.IO) { probeSafely { localRouteRuleStore.list() } }
                .onSuccess { rules ->
                    if (localRuleSnapshotOrder.acceptRead(localRuleRead)) {
                        mutableLocalRouteRuleState.update { it.copy(rules = rules) }
                    }
                }
        }
    }

    fun importPolicyPack(uri: Uri) {
        if (mutablePolicyPackState.value.running) return
        discardPolicyImport()
        val ticket = policyImportEpoch
        policyPackReload.mutationStarted()
        mutablePolicyPackState.update { it.copy(running = true, error = null, message = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                probeSafely {
                    val raw = getApplication<Application>().contentResolver.openInputStream(uri)?.use {
                        readBounded(it, MAX_POLICY_PACK_BYTES)
                    } ?: error("无法读取策略包")
                    // Never persist or display a document provider URI as publisher identity.
                    policyPackStore.previewImport(PolicyPackCodec.decode(Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString(), "local://policy-file"))
                }
            }
            if (ticket == policyImportEpoch) {
                result.onSuccess { stagedPolicyImport.value = it }
                mutablePolicyPackState.update { it.copy(running = false, error = if (result.isFailure) "策略包格式、版本或签名不符合要求" else null) }
            } else mutablePolicyPackState.update { it.copy(running = false) }
            policyPackReload.mutationFinished(succeeded = false)
        }
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > maxBytes) error("策略包超过 ${maxBytes / 1024} KiB 限制")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    fun setPolicyPackActive(id: String, active: Boolean) {
        mutatePolicyPack(if (active) "策略包已启用" else "策略包已停用", "策略包状态更新失败",
            "策略包状态已变更，正在安全更新运行配置") { policyPackStore.setActive(id, active) }
    }

    fun deletePolicyPack(id: String) {
        mutatePolicyPack("策略包已删除", "策略包删除失败", "策略包已删除，正在安全更新运行配置") {
            policyPackStore.delete(id)
        }
    }

    private fun mutatePolicyPack(message: String, failure: String, reloadMessage: String, mutation: () -> Unit) {
        if (mutablePolicyPackState.value.running) return
        policyPackReload.mutationStarted()
        mutablePolicyPackState.update { it.copy(running = true, error = null, message = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { probeSafely { mutation(); policyPackStore.list() } }
            result.onSuccess { packs ->
                mutablePolicyPackState.value = PolicyPackState(packs = packs, message = message)
                reloadAfterSave(reloadMessage)
            }.onFailure {
                mutablePolicyPackState.update { it.copy(running = false, error = failure) }
            }
            policyPackReload.mutationFinished(result.isSuccess)
        }
    }

    fun addLocalRouteRule(
        type: LocalRuleType,
        value: String,
        action: LocalRuleAction,
        onComplete: (Boolean) -> Unit = {},
    ) = addLocalRuleTarget(type, value, action, null, onComplete)

    fun addLocalRuleTarget(type: LocalRuleType, value: String, action: LocalRuleAction, group: String?, onComplete: (Boolean) -> Unit) {
        val normalized = runCatching {
            LocalRouteRuleValidator.normalize(LocalRouteRule(type = type, value = value, action = action, groupId = group))
        }.getOrElse { error ->
            mutableLocalRouteRuleState.update { it.copy(error = error.message ?: "规则无效") }
            onComplete(false)
            return
        }
        viewModelScope.launch {
            var added = false
            localRuleMutations.withLock {
                withContext(Dispatchers.IO) { probeSafely { localRouteRuleStore.edit { it + normalized } } }
                    .onSuccess { next ->
                        added = true
                        publishSavedLocalRules(next)
                        reloadAfterSave("本地路由规则已添加，正在安全更新运行配置")
                    }
                    .onFailure { error ->
                        mutableLocalRouteRuleState.update { it.copy(error = error.message ?: "规则无效") }
                    }
            }
            onComplete(added)
        }
    }

    internal fun saveConnectionRule(
        rule: LocalRouteRule, app: ConnectionSeed?, exit: RuleExit, minutes: Int, done: (Boolean) -> Unit,
    ) {
        if (app == null && minutes == 0 && exit.pinned == null) {
            addLocalRuleTarget(rule.type, rule.value, exit.action, exit.group, done)
            return
        }
        val context = getApplication<Application>()
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                probeSafely {
                    val owner = app?.let { io.weave.client.apps.InstalledAppRepository(context)
                        .connectionOwner(it.uid)?.appAt(it.at)?.packageName }
                    if (app != null) require(owner != null && owner == app.owner)
                    val store = io.weave.client.data.NetworkProfileStore(context)
                    val current = store.read()
                    if (owner != null) require(io.weave.client.data.AppRouteStore(context).snapshot().none {
                        it.packageName == owner && it.target.kind == io.weave.client.domain.RouteKind.BLOCK
                    })
                    val clock = io.weave.client.routing.RuleClock.now(context)
                    val until = clock.deadline(minutes)
                    val action = if (exit.group != null) io.weave.client.routing.DestinationAction.GROUP
                        else io.weave.client.routing.DestinationAction.valueOf(exit.action.name)
                    val row = io.weave.client.routing.AppDomainRule(owner.orEmpty(), rule.value, action, group = exit.group,
                        until = until, created = clock.takeIf { minutes != 0 }, type = rule.type, pinned = exit.pinned)
                    val rows = current.profiles.appRules
                    require(rows.none { it.selector == row.selector })
                    store.save(current, current.profiles.copy(appRules = rows + row))
                }
            }
            if (result.isSuccess) reloadAfterSave("正在安全应用新规则")
            done(result.isSuccess)
        }
    }

    internal fun commitRuleBatch(base: List<LocalRouteRule>, changed: List<LocalRouteRule>, done: (Boolean) -> Unit) {
        viewModelScope.launch {
            val result = localRuleMutations.withLock {
                withContext(Dispatchers.IO) {
                    probeSafely {
                        localRouteRuleStore.edit { current ->
                            require(current == base)
                            changed.map(LocalRouteRuleValidator::normalize)
                        }
                    }
                }.onSuccess {
                    publishSavedLocalRules(it)
                    reloadAfterSave("本地路由规则已添加，正在安全更新运行配置")
                }
            }
            done(result.isSuccess)
        }
    }

    internal fun changeUnusedRule(rule: LocalRouteRule, row: io.weave.client.core.diagnostics.RuleUse? = null) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            localRuleMutations.withLock {
                val result = withContext(Dispatchers.IO) {
                    try {
                        val state = io.weave.client.core.vpn.VpnRuntimeState.snapshot
                        val stats = state.value.ruleStats
                        val fresh = if (row == null) null else io.weave.client.core.diagnostics.CoreApi(app)
                            .ruleUsage().unused.single { it.index == row.index && it.label == row.label && it.exit == row.exit }
                        val next = localRouteRuleStore.edit { current ->
                            if (fresh != null) {
                                check(stats == state.value.ruleStats &&
                                    unusedRule(fresh, stats, android.os.SystemClock.elapsedRealtime(), current) == rule)
                            } else check(rule == mutableUndo.value && rule.copy(enabled = false) in current)
                            current.map { if (it.id == rule.id) rule.copy(enabled = fresh == null) else it }
                        }
                        Result.success(next)
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { Result.failure(error) }
                }
                result.onSuccess {
                    publishSavedLocalRules(it)
                    mutableUndo.value = rule.takeIf { row != null }
                    reloadAfterSave("本地路由规则已更新，正在安全应用")
                }.onFailure { StatusBus.post("规则更新失败") }
            }
        }
    }

    fun setLocalRouteRuleEnabled(id: String, enabled: Boolean) {
        viewModelScope.launch {
            localRuleMutations.withLock {
                withContext(Dispatchers.IO) {
                    probeSafely {
                        localRouteRuleStore.edit { current ->
                            current.map { rule -> if (rule.id == id) rule.copy(enabled = enabled) else rule }
                        }
                    }
                }.onSuccess { next ->
                    publishSavedLocalRules(next)
                    reloadAfterSave("本地路由规则已更新，正在安全应用")
                }.onFailure { error ->
                    mutableLocalRouteRuleState.update { it.copy(error = error.message ?: "规则更新失败") }
                }
            }
        }
    }

    fun deleteLocalRouteRule(id: String) {
        viewModelScope.launch {
            localRuleMutations.withLock {
                withContext(Dispatchers.IO) {
                    probeSafely {
                        localRouteRuleStore.edit { current -> current.filterNot { it.id == id } }
                    }
                }.onSuccess { next ->
                    publishSavedLocalRules(next)
                    reloadAfterSave("本地路由规则已删除，正在安全应用")
                }.onFailure { error ->
                    mutableLocalRouteRuleState.update { it.copy(error = error.message ?: "规则删除失败") }
                }
            }
        }
    }

    private fun publishSavedLocalRules(rules: List<LocalRouteRule>) {
        mutableUndo.value = null
        localRuleSnapshotOrder.localWritePublished()
        mutableLocalRouteRuleState.value = LocalRouteRuleState(rules)
    }

    fun clearLocalRouteRuleError() {
        mutableLocalRouteRuleState.update { it.copy(error = null) }
    }


    // Remote rule sets -------------------------------------------------------------------


    fun loadRuleSets() {
        val request = ruleSetSnapshotOrder.beginRead()
        viewModelScope.launch {
            val sets = withContext(Dispatchers.IO) { probeSafely {
                // A crash between an opt-in write and JobScheduler.schedule is healed on next open.
                io.weave.client.routing.SignedRuleUpdateScheduler.reconcile(getApplication(), ruleSetStore)
                ruleSetStore.list()
            } }
            if (!ruleSetSnapshotOrder.acceptRead(request)) return@launch
            sets.onSuccess { value -> mutableRuleSetState.update { it.copy(sets = value, error = null) } }
                .onFailure { mutableRuleSetState.update { it.copy(error = "规则集读取失败，原数据已保留") } }
        }
    }

    /** Adds a new set or re-downloads an existing one, then hot-reloads a running tunnel. */
    fun saveRuleSet(candidate: io.weave.client.routing.RemoteRuleSet, onResult: (Boolean) -> Unit) =
        updateRuleSet(candidate, rotate = false, onResult)

    fun rotateRuleSetSigner(candidate: io.weave.client.routing.RemoteRuleSet, onResult: (Boolean) -> Unit) =
        updateRuleSet(candidate, rotate = true, onResult)

    private fun updateRuleSet(candidate: io.weave.client.routing.RemoteRuleSet, rotate: Boolean, onResult: (Boolean) -> Unit) {
        if (mutableRuleSetState.value.running) return
        mutableRuleSetState.update { it.copy(running = true, error = null) }
        viewModelScope.launch {
            ruleSetMutations.withLock {
                withContext(Dispatchers.IO) { probeSafely {
                    if (rotate) ruleSetStore.rotatePublisher(candidate) else ruleSetStore.refresh(candidate)
                    io.weave.client.routing.SignedRuleUpdateScheduler.reconcile(getApplication(), ruleSetStore)
                    ruleSetStore.list()
                } }
                    .onSuccess { sets ->
                        ruleSetSnapshotOrder.localWritePublished()
                        mutableRuleSetState.value = RuleSetState(sets = sets)
                        onResult(true)
                        reloadAfterSave("正在应用远程规则集")
                    }
                    .onFailure { error ->
                        mutableRuleSetState.update { it.copy(running = false, error = error.message ?: "规则集更新失败") }
                        onResult(false)
                    }
            }
        }
    }

    fun refreshAllRuleSets() {
        if (mutableRuleSetState.value.running) return
        mutableRuleSetState.update { it.copy(running = true, error = null) }
        viewModelScope.launch {
            ruleSetMutations.withLock {
                var failures = 0
                val result = withContext(Dispatchers.IO) { probeSafely {
                    ruleSetStore.list().forEach { set ->
                        if (probeSafely { ruleSetStore.refresh(set) }.isFailure) failures++
                    }
                    ruleSetStore.list()
                } }
                result.onSuccess { sets ->
                    ruleSetSnapshotOrder.localWritePublished()
                    mutableRuleSetState.value = RuleSetState(
                        sets = sets,
                        error = if (failures > 0) "有 $failures 个规则集更新失败，已保留旧版本" else null,
                    )
                    reloadAfterSave("正在应用远程规则集")
                }.onFailure {
                    mutableRuleSetState.update { it.copy(running = false, error = "规则集读取失败，原数据已保留") }
                }
            }
        }
    }

    fun setRuleSetEnabled(id: String, enabled: Boolean) {
        mutateRuleSet { ruleSetStore.setEnabled(id, enabled) }
    }

    fun setRuleSetAutoRefresh(id: String, enabled: Boolean) {
        mutateRuleSet(reload = false) { ruleSetStore.setAutoRefresh(id, enabled) }
    }

    fun restoreRuleSetHistory(id: String, revision: String?) {
        mutateRuleSet { ruleSetStore.restorePrevious(id, revision) }
    }

    fun deleteRuleSet(id: String) {
        mutateRuleSet { ruleSetStore.delete(id) }
    }

    private fun mutateRuleSet(reload: Boolean = true, mutation: () -> Unit) {
        viewModelScope.launch {
            ruleSetMutations.withLock {
                withContext(Dispatchers.IO) { probeSafely {
                    mutation()
                    io.weave.client.routing.SignedRuleUpdateScheduler.reconcile(getApplication(), ruleSetStore)
                    ruleSetStore.list()
                } }
                    .onSuccess { sets ->
                        ruleSetSnapshotOrder.localWritePublished()
                        mutableRuleSetState.update { it.copy(sets = sets, error = null) }
                        if (reload) reloadAfterSave("正在应用远程规则集")
                    }.onFailure { error ->
                        mutableRuleSetState.update { it.copy(error = error.message ?: "规则集更新失败") }
                    }
            }
        }
    }

    private fun reloadAfterSave(message: String) {
        try {
            if (WeaveVpnService.reloadAfterSave(getApplication())) StatusBus.post(message)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            StatusBus.post("已保存，但未能发起 VPN 配置重载。请重新连接以应用更改。")
        }
    }

    private suspend fun <T> probeSafely(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private companion object {
        const val MAX_POLICY_PACK_BYTES = 512 * 1024
    }
}
