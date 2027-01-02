package dev.kg.manifest;

import java.util.List;
import java.util.Map;

/** A parsed {@code knowledge-graph.yaml} manifest: kg name to its entry. */
public record KgManifest(Map<String, KgEntry> knowledgeGraphs) {

    /**
     * One knowledge graph entry of a manifest. The YAML form is a mapping with a
     * {@code files} list; extra keys are tolerated so future per-kg details
     * (description, read-only flag, ...) need no format change.
     */
    public record KgEntry(List<String> files) {
    }
}
