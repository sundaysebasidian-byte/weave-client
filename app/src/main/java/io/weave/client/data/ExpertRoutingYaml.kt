package io.weave.client.data

import java.io.StringReader
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.error.MarkedYAMLException
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.nodes.*

/** Bounded and read-only. No YAML object construction and no serialization of source values. */
internal object ExpertRoutingYaml {
    const val MAX_TEXT = 24_576
    private val labelPattern = Regex("[A-Za-z0-9][A-Za-z0-9_. -]{0,63}")
    private val hostLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
    private val directTargets = setOf("DIRECT", "REJECT")
    enum class Reason { TOO_LARGE, YAML, UNSUPPORTED, DUPLICATE, VALUE, REFERENCE, RULE_ORDER }
    class Issue(val line: Int, val reason: Reason, val baseline: Boolean = false) : IllegalArgumentException()
    data class Count(val added: Int, val removed: Int, val changed: Int, val reordered: Boolean)
    data class Review(val proxies: Count, val groups: Count, val rules: Count, val ruleLines: List<Pair<Int, Int>>)
    private data class Rule(val selector: String, val target: String, val line: Int)
    private class Document(val proxies: Map<String, Map<String, String>>, val groups: Map<String, List<String>>, val rules: List<Rule>)

    fun validate(source: String) { parse(source) }

    fun compare(baseline: String, draft: String): Review {
        val old = try { parse(baseline) } catch (e: Issue) { throw Issue(e.line, e.reason, baseline = true) }
        val new = parse(draft)
        val oldUnique = old.rules.groupingBy(Rule::selector).eachCount().filterValues { it == 1 }.keys
        val newUnique = new.rules.groupingBy(Rule::selector).eachCount().filterValues { it == 1 }.keys
        val comparable = oldUnique intersect newUnique
        val previous = old.rules.filter { it.selector in comparable }.associateBy(Rule::selector)
        val changed = new.rules.mapNotNull { next ->
            previous[next.selector]?.takeIf { it.target != next.target }?.let { it.line to next.line }
        }
        fun priority(rules: List<Rule>): List<Pair<String, String?>> =
            rules.map { it.selector to it.target.takeUnless { _ -> it.selector in comparable } }
        val before = priority(old.rules)
        val after = priority(new.rules)
        val newCounts = after.groupingBy { it }.eachCount()
        val common = before.groupingBy { it }.eachCount().mapValues { (item, n) -> minOf(n, newCounts[item] ?: 0) }
        fun shared(rows: List<Pair<String, String?>>): List<Pair<String, String?>> {
            val count = common.toMutableMap()
            return rows.filter { row ->
                val n = count[row] ?: 0
                if (n > 0) count[row] = n - 1
                n > 0
            }
        }
        val kept = common.values.sum()
        return Review(count(old.proxies, new.proxies), count(old.groups, new.groups),
            Count(after.size - kept, before.size - kept, changed.size, shared(before) != shared(after)), changed)
    }

    private fun parse(source: String): Document {
        if (source.length > MAX_TEXT) throw Issue(1, Reason.TOO_LARGE)
        val root = try {
            val options = LoaderOptions().apply {
                codePointLimit = MAX_TEXT; nestingDepthLimit = 10; maxAliasesForCollections = 0
            }
            val docs = Yaml(options).composeAll(StringReader(source)).iterator()
            if (!docs.hasNext()) throw Issue(1, Reason.YAML)
            docs.next().also { if (docs.hasNext()) fail(docs.next(), Reason.UNSUPPORTED) }
        } catch (e: MarkedYAMLException) {
            throw Issue((e.problemMark?.line ?: 0) + 1, Reason.YAML)
        } catch (_: YAMLException) {
            throw Issue(1, Reason.YAML)
        }
        val top = fields(root, "proxies", "proxy-groups", "rules")
        val proxies = linkedMapOf<String, Map<String, String>>()
        val groups = linkedMapOf<String, List<String>>()
        for (node in top["proxies"]?.let(::sequence).orEmpty()) {
            val values = fields(node, "name", "type", "server", "port", "username", "password", "udp")
            val name = label(required(values, "name", node), proxies.keys)
            val kind = required(values, "type", node)
            if (scalar(kind) != "socks5") fail(kind, Reason.UNSUPPORTED)
            val server = required(values, "server", node)
            if (!host(scalar(server))) fail(server, Reason.VALUE)
            val port = required(values, "port", node)
            val raw = scalar(port, Tag.INT)
            val number = raw.toIntOrNull()
            if (number == null || raw != number.toString() || number !in 1..65535) fail(port, Reason.VALUE)
            if (("username" in values) != ("password" in values)) fail(node, Reason.VALUE)
            for (key in listOf("username", "password")) values[key]?.let {
                if (scalar(it).length !in 1..256) fail(it, Reason.VALUE)
            }
            values["udp"]?.let { if (scalar(it, Tag.BOOL) !in setOf("true", "false")) fail(it, Reason.VALUE) }
            proxies[name] = values.filterKeys { it != "name" }.mapValues { (_, value) -> (value as ScalarNode).value }
        }
        for (node in top["proxy-groups"]?.let(::sequence).orEmpty()) {
            val values = fields(node, "name", "type", "proxies")
            val name = label(required(values, "name", node), groups.keys, proxies.keys)
            val kind = required(values, "type", node)
            if (scalar(kind) != "select") fail(kind, Reason.UNSUPPORTED)
            val memberNode = required(values, "proxies", node)
            val members = sequence(memberNode).map {
                scalar(it).also { member -> if (member !in proxies && member !in directTargets) fail(it, Reason.REFERENCE) }
            }
            if (members.isEmpty()) fail(memberNode, Reason.VALUE)
            if (members.toSet().size != members.size) fail(memberNode, Reason.DUPLICATE)
            groups[name] = members
        }
        val ruleNode = required(top, "rules", root)
        val ruleNodes = sequence(ruleNode)
        if (ruleNodes.isEmpty()) fail(ruleNode, Reason.VALUE)
        val rules = ruleNodes.mapIndexed { i, node ->
            val parts = scalar(node).split(',').map(String::trim)
            when (parts.first()) {
                "MATCH" -> if (parts.size != 2 || i != ruleNodes.lastIndex) fail(node, Reason.RULE_ORDER)
                "DOMAIN", "DOMAIN-SUFFIX" -> if (parts.size != 3 || !host(parts[1])) fail(node, Reason.VALUE)
                else -> fail(node, Reason.UNSUPPORTED)
            }
            if (i == ruleNodes.lastIndex && parts.first() != "MATCH") fail(node, Reason.RULE_ORDER)
            val target = parts.last()
            if (target !in directTargets && target !in proxies && target !in groups) fail(node, Reason.REFERENCE)
            Rule(parts.dropLast(1).joinToString(","), target, node.startMark.line + 1)
        }
        return Document(proxies, groups, rules)
    }

    private fun host(s: String) = s.length in 1..253 && s.split('.').all(hostLabel::matches)
    private fun label(node: Node, used: Set<String>, other: Set<String> = emptySet()) = scalar(node).also {
        if (!labelPattern.matches(it) || it.trim() != it || it in directTargets) fail(node, Reason.VALUE)
        if (it in used || it in other) fail(node, Reason.DUPLICATE)
    }
    private fun required(fields: Map<String, Node>, key: String, node: Node) = fields[key] ?: fail(node, Reason.VALUE)
    private fun plain(node: Node, tag: Tag) {
        if (node.anchor != null || node.tag != tag) fail(node, Reason.UNSUPPORTED)
    }
    private fun fields(node: Node, vararg allowed: String): Map<String, Node> {
        plain(node, Tag.MAP)
        if (node !is MappingNode) fail(node, Reason.UNSUPPORTED)
        return buildMap {
            for (entry in node.value) {
                val key = scalar(entry.keyNode)
                if (key !in allowed) fail(entry.keyNode, Reason.UNSUPPORTED)
                if (put(key, entry.valueNode) != null) fail(entry.keyNode, Reason.DUPLICATE)
            }
        }
    }
    private fun sequence(node: Node): List<Node> {
        plain(node, Tag.SEQ)
        if (node !is SequenceNode) fail(node, Reason.UNSUPPORTED)
        return node.value.also { if (it.size > 128) fail(node, Reason.TOO_LARGE) }
    }
    private fun scalar(node: Node, tag: Tag = Tag.STR): String {
        plain(node, tag)
        if (node !is ScalarNode) fail(node, Reason.UNSUPPORTED)
        return node.value
    }
    private fun fail(node: Node, reason: Reason): Nothing = throw Issue(node.startMark.line + 1, reason)
    private fun <K, V> count(a: Map<K, V>, b: Map<K, V>): Count {
        val shared = a.keys intersect b.keys
        return Count(b.size - shared.size, a.size - shared.size, shared.count { a[it] != b[it] },
            a.keys.filter(shared::contains) != b.keys.filter(shared::contains))
    }
}
