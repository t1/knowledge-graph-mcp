package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import dev.kg.store.KnowledgeGraph;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
/**
 * Session-scoped registry of knowledge graphs (kgs). Keyed by MCP connection (session) id:
 * a session can only ever see and access its own kgs — a foreign kg name is
 * indistinguishable from a non-existent one.
 */
public class KgRegistry {

    private final Map<String, Map<String, KnowledgeGraph>> bySession = new ConcurrentHashMap<>();

    public KnowledgeGraph createKg(String sessionId, String name, GraphFileStore store, List<Path> files) {
        var kgs = bySession.computeIfAbsent(sessionId, _ -> new ConcurrentHashMap<>());
        var kg = new KnowledgeGraph(name, store, files.toArray(Path[]::new));
        kgs.put(name, kg);
        return kg;
    }

    public Optional<KnowledgeGraph> getKg(String sessionId, String name) {
        return Optional.ofNullable(bySession.getOrDefault(sessionId, Map.of()).get(name));
    }

    public List<String> listKgs(String sessionId) {
        return bySession.getOrDefault(sessionId, Map.of()).keySet().stream().sorted().toList();
    }

    /** Removes a kg from a session (files on disk are untouched). */
    public boolean unloadKg(String sessionId, String name) {
        var kgs = bySession.get(sessionId);
        if (kgs == null) return false;
        return kgs.remove(name) != null;
    }

    /**
     * Maps each session id to the sorted names of its kgs that contain the given file.
     * Used to push change notifications to every session affected by a file change.
     */
    public Map<String, List<String>> sessionsAndKgsUsingFile(Path file) {
        var normalized = file.toAbsolutePath().normalize();
        var result = new TreeMap<String, List<String>>();
        for (var entry : bySession.entrySet()) {
            var kgs = entry.getValue().values().stream()
                    .filter(kg -> kg.files().stream().anyMatch(f -> f.toAbsolutePath().normalize().equals(normalized)))
                    .map(KnowledgeGraph::name)
                    .sorted()
                    .toList();
            if (!kgs.isEmpty()) result.put(entry.getKey(), kgs);
        }
        return result;
    }
}
