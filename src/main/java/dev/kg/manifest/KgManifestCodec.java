package dev.kg.manifest;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Codec for {@code knowledge-graph.yaml} manifests:
 *
 * <pre>
 * knowledge-graphs:
 *   domain:
 *     files:
 *       - data/ontology.ttl
 *       - ../shared/vocab.ttl
 *       - https://example.org/remote.ttl
 * </pre>
 *
 * Strict about the nested shape — a kg entry must be a mapping with a {@code files}
 * list (the old bare-list style is rejected) — but tolerant of extra entry keys, so
 * future per-kg details can be added without a format change.
 */
public final class KgManifestCodec {

    public static final String ROOT_KEY = "knowledge-graphs";
    public static final String FILES_KEY = "files";

    private KgManifestCodec() {
    }

    /** Parses manifest YAML. Kg names come back sorted for deterministic processing. */
    public static KgManifest parse(String text) {
        Object doc = new Yaml().load(text == null ? "" : text);
        if (doc == null) return new KgManifest(Map.of());
        if (!(doc instanceof Map<?, ?> top)) {
            throw new KgManifestException("manifest must be a mapping with a '" + ROOT_KEY + "' key");
        }
        var kgsNode = top.get(ROOT_KEY);
        if (kgsNode == null) {
            throw new KgManifestException("manifest is missing the '" + ROOT_KEY + "' key");
        }
        if (!(kgsNode instanceof Map<?, ?> kgsMap)) {
            throw new KgManifestException("'" + ROOT_KEY + "' must be a mapping of kg name to entry");
        }
        var result = new TreeMap<String, KgManifest.KgEntry>();
        for (var e : kgsMap.entrySet()) {
            var name = kgName(e.getKey());
            result.put(name, parseEntry(name, e.getValue()));
        }
        return new KgManifest(result);
    }

    private static String kgName(Object key) {
        if (!(key instanceof String name)) {
            throw new KgManifestException(ROOT_KEY + " keys must be kg names (strings), got: " + key);
        }
        return name;
    }

    private static KgManifest.KgEntry parseEntry(String name, Object node) {
        if (!(node instanceof Map<?, ?> entry)) {
            throw new KgManifestException("knowledge graph '" + name + "' must be a mapping with a '"
                    + FILES_KEY + "' list, got: " + node);
        }
        if (!(entry.get(FILES_KEY) instanceof List<?> filesList)) {
            throw new KgManifestException("knowledge graph '" + name + "' is missing its '" + FILES_KEY + "' list");
        }
        var files = new ArrayList<String>();
        for (var f : filesList) {
            if (!(f instanceof String s)) {
                throw new KgManifestException("files of kg '" + name + "' must be strings, got: " + f);
            }
            files.add(s);
        }
        return new KgManifest.KgEntry(List.copyOf(files));
    }

    /** Renders a manifest in the nested block form that {@link #parse(String)} reads back. */
    public static String render(KgManifest manifest) {
        var options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        var kgs = new LinkedHashMap<String, Object>();
        for (var e : manifest.knowledgeGraphs().entrySet()) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put(FILES_KEY, new ArrayList<>(e.getValue().files()));
            kgs.put(e.getKey(), entry);
        }
        var root = new LinkedHashMap<String, Object>();
        root.put(ROOT_KEY, kgs);
        return new Yaml(options).dump(root);
    }
}
