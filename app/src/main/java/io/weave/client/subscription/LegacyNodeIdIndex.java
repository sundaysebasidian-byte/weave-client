package io.weave.client.subscription;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Matches old node rows in order during one repair. Add the old rows before taking any match. */
final class LegacyNodeIdIndex {
    private final UnaryOperator<String> decodeLegacyName;
    private final Map<String, Map<String, ArrayDeque<Row>>> exact = new HashMap<>();
    private final ArrayList<Row> possibleAliases = new ArrayList<>();
    private Map<String, Map<String, ArrayDeque<Row>>> aliases;

    LegacyNodeIdIndex(UnaryOperator<String> decodeLegacyName) {
        this.decodeLegacyName = decodeLegacyName;
    }

    void add(String id, String name, String protocol) {
        Row row = new Row(id, name, protocol);
        append(exact, name, row);
        // YamlNodeName changes only escaped names.
        if (name.indexOf('\\') >= 0) possibleAliases.add(row);
    }

    String take(String name, String protocol) {
        Row row = takeUnused(exact, name, protocol);
        if (row != null) return row.id;

        if (aliases == null) {
            if (possibleAliases.isEmpty()) return null;
            aliases = new HashMap<>();
            for (Row candidate : possibleAliases) {
                if (candidate.used) continue;
                String decoded = decodeLegacyName.apply(candidate.name);
                if (!decoded.equals(candidate.name)) append(aliases, decoded, candidate);
            }
            possibleAliases.clear();
        }
        row = takeUnused(aliases, name, protocol);
        return row != null ? row.id : null;
    }

    private static void append(Map<String, Map<String, ArrayDeque<Row>>> index, String name, Row row) {
        index.computeIfAbsent(row.protocol, ignored -> new HashMap<>())
                .computeIfAbsent(name, ignored -> new ArrayDeque<>(1))
                .addLast(row);
    }

    private static Row takeUnused(Map<String, Map<String, ArrayDeque<Row>>> index, String name, String protocol) {
        Map<String, ArrayDeque<Row>> byName = index.get(protocol);
        ArrayDeque<Row> candidates = byName == null ? null : byName.get(name);
        if (candidates == null) return null;
        Row row;
        while ((row = candidates.pollFirst()) != null) {
            if (!row.used) {
                row.used = true;
                return row;
            }
        }
        return null;
    }

    private static final class Row {
        final String id;
        final String name;
        final String protocol;
        boolean used;

        Row(String id, String name, String protocol) {
            this.id = id;
            this.name = name;
            this.protocol = protocol;
        }
    }
}
