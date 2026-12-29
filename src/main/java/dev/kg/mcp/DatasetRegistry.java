package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import dev.kg.store.KnowledgeDataset;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
/**
 * Session-scoped registry of knowledge sets. Keyed by MCP connection (session) id:
 * a session can only ever see and access its own sets — a foreign set name is
 * indistinguishable from a non-existent one.
 */
public class DatasetRegistry {

    private final Map<String, Map<String, KnowledgeDataset>> bySession = new ConcurrentHashMap<>();

    public KnowledgeDataset createDataset(String sessionId, String name, GraphFileStore store, List<Path> files) {
        var sets = bySession.computeIfAbsent(sessionId, _ -> new ConcurrentHashMap<>());
        var set = new KnowledgeDataset(name, store, files.toArray(Path[]::new));
        sets.put(name, set);
        return set;
    }

    public Optional<KnowledgeDataset> getDataset(String sessionId, String name) {
        return Optional.ofNullable(bySession.getOrDefault(sessionId, Map.of()).get(name));
    }

    public List<String> listDatasets(String sessionId) {
        return bySession.getOrDefault(sessionId, Map.of()).keySet().stream().sorted().toList();
    }

    /** Removes a dataset from a session (files on disk are untouched). */
    public boolean unloadDataset(String sessionId, String name) {
        var sets = bySession.get(sessionId);
        if (sets == null) return false;
        return sets.remove(name) != null;
    }

    /**
     * Maps each session id to the sorted names of its sets that contain the given file.
     * Used to push change notifications to every session affected by a file change.
     */
    public Map<String, List<String>> sessionsAndDatasetsUsingFile(Path file) {
        var normalized = file.toAbsolutePath().normalize();
        var result = new TreeMap<String, List<String>>();
        for (var entry : bySession.entrySet()) {
            var sets = entry.getValue().values().stream()
                    .filter(set -> set.files().stream().anyMatch(f -> f.toAbsolutePath().normalize().equals(normalized)))
                    .map(KnowledgeDataset::name)
                    .sorted()
                    .toList();
            if (!sets.isEmpty()) result.put(entry.getKey(), sets);
        }
        return result;
    }
}
