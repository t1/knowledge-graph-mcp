package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import dev.kg.store.KnowledgeSet;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
/**
 * Session-scoped registry of knowledge sets. Keyed by MCP connection (session) id:
 * a session can only ever see and access its own sets — a foreign set name is
 * indistinguishable from a non-existent one.
 */
public class SetRegistry {

    private final Map<String, Map<String, KnowledgeSet>> bySession = new ConcurrentHashMap<>();

    public KnowledgeSet createSet(String sessionId, String name, GraphFileStore store, List<Path> files) {
        var sets = bySession.computeIfAbsent(sessionId, _ -> new ConcurrentHashMap<>());
        var set = new KnowledgeSet(name, store, files.toArray(Path[]::new));
        sets.put(name, set);
        return set;
    }

    public Optional<KnowledgeSet> getSet(String sessionId, String name) {
        return Optional.ofNullable(bySession.getOrDefault(sessionId, Map.of()).get(name));
    }

    public List<String> listSets(String sessionId) {
        return bySession.getOrDefault(sessionId, Map.of()).keySet().stream().sorted().toList();
    }

    /**
     * Maps each session id to the sorted names of its sets that contain the given file.
     * Used to push change notifications to every session affected by a file change.
     */
    public Map<String, List<String>> sessionsAndSetsUsingFile(Path file) {
        var normalized = file.toAbsolutePath().normalize();
        var result = new java.util.TreeMap<String, List<String>>();
        for (var entry : bySession.entrySet()) {
            var sets = entry.getValue().values().stream()
                    .filter(set -> set.files().stream().anyMatch(f -> f.toAbsolutePath().normalize().equals(normalized)))
                    .map(KnowledgeSet::name)
                    .sorted()
                    .toList();
            if (!sets.isEmpty()) result.put(entry.getKey(), sets);
        }
        return result;
    }
}
