package io.weave.client.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.remember
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.domain.Subscription
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.MemberFilter

/** Retain overflow evidence for the existing MemberFilter.valid() save gate. */
internal fun boundedGroupFilterDraft(value: String, limit: Int): String {
    val cap = limit + 1
    if (value.length <= cap) return value
    val end = if (value[cap - 1].isHighSurrogate() && value[cap].isLowSurrogate()) cap + 1 else cap
    return value.substring(0, end)
}

internal enum class GroupMode(val label: Int) { FIXED(R.string.advanced_group_fixed), FILTER(R.string.advanced_group_filter), NESTED(R.string.advanced_group_nested) }

@Composable
internal fun GroupMembershipEditor(
    enabled: Boolean, mode: GroupMode, choose: (GroupMode) -> Unit, subscriptions: List<Subscription>, filter: MemberFilter,
    update: (MemberFilter) -> Unit, groups: List<CustomProxyGroup>, children: List<String>, selectChild: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GroupMode.entries.forEach { item -> FilterChip(selected = item == mode, enabled = enabled,
                onClick = { choose(item) }, modifier = Modifier.testTag("group-mode-${item.name}"), label = { Text(stringResource(item.label),translate = false) }) }
        }
        if (mode == GroupMode.FILTER) {
            val available = remember(subscriptions) { subscriptions.filter(Subscription::hasRuntimePayload) }
            LazyRow(Modifier.fillMaxWidth().testTag("group-filter-sources"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(available, key = { it.id }) { sub ->
                    FilterChip(selected = filter.subscriptionId == sub.id, enabled = enabled, onClick = { update(filter.copy(subscriptionId=sub.id)) },
                        label = { Text(sub.name,translate = false) })
                }
            }
            OutlinedTextField(filter.include,{ update(filter.copy(include=boundedGroupFilterDraft(it, 64))) },label = {
                Text(stringResource(R.string.advanced_group_includes),translate = false) },enabled=enabled,singleLine=true,
                isError=filter.include.length > 64,
                supportingText=if (filter.include.length > 64) ({ Text("${filter.include.length}/64", translate = false) }) else null,
                modifier=Modifier.fillMaxWidth().testTag("group-filter-include"))
            OutlinedTextField(filter.exclude,{ update(filter.copy(exclude=boundedGroupFilterDraft(it, 64))) },label = {
                Text(stringResource(R.string.advanced_group_excludes),translate = false) },enabled=enabled,singleLine=true,
                isError=filter.exclude.length > 64,
                supportingText=if (filter.exclude.length > 64) ({ Text("${filter.exclude.length}/64", translate = false) }) else null,
                modifier=Modifier.fillMaxWidth())
            OutlinedTextField(filter.protocol,{ update(filter.copy(protocol=boundedGroupFilterDraft(it, 24))) },label = {
                Text(stringResource(R.string.advanced_group_protocol),translate = false) },enabled=enabled,singleLine=true,
                isError=filter.protocol.length > 24,
                supportingText=if (filter.protocol.length > 24) ({ Text("${filter.protocol.length}/24", translate = false) }) else null,
                modifier=Modifier.fillMaxWidth())
        } else if (mode == GroupMode.NESTED) {
            Text(stringResource(R.string.advanced_group_child_hint),translate = false,style=MaterialTheme.typography.bodySmall)
            groups.forEach { child -> FilterChip(selected = child.id in children, onClick = { selectChild(child.id) },
                enabled = enabled && (child.id in children || children.size < 8), label = { Text(child.name,translate = false) }) }
        }
    }
}
