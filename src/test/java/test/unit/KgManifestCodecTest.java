package test.unit;

import dev.kg.manifest.KgManifest;
import dev.kg.manifest.KgManifestCodec;
import dev.kg.manifest.KgManifestException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.BDDAssertions.then;
import static org.assertj.core.api.BDDAssertions.thenThrownBy;

class KgManifestCodecTest {

    @Test void shouldParseNestedManifest() {
        var manifest = KgManifestCodec.parse("""
                knowledge-graphs:
                  domain:
                    files:
                      - data/ontology.ttl
                      - ../shared/vocab.ttl
                      - https://w3id.org/ddd-knowledge-graph/
                  examples:
                    files:
                      - examples.ttl
                """);

        then(manifest.knowledgeGraphs()).containsOnlyKeys("domain", "examples");
        then(manifest.knowledgeGraphs().get("domain").files())
                .containsExactly("data/ontology.ttl", "../shared/vocab.ttl", "https://w3id.org/ddd-knowledge-graph/");
        then(manifest.knowledgeGraphs().get("examples").files()).containsExactly("examples.ttl");
    }

    @Test void shouldTolerateExtraEntryKeysForFutureDetails() {
        var manifest = KgManifestCodec.parse("""
                knowledge-graphs:
                  domain:
                    description: the core ontology
                    files: [a.ttl]
                """);

        then(manifest.knowledgeGraphs().get("domain").files()).containsExactly("a.ttl");
    }

    @Test void shouldRejectOldStyleBareListEntry() {
        thenThrownBy(() -> KgManifestCodec.parse("""
                knowledge-graphs:
                  domain:
                    - a.ttl
                """)).isInstanceOf(KgManifestException.class)
                .hasMessageContaining("domain").hasMessageContaining("files");
    }

    @Test void shouldRejectEntryWithoutFiles() {
        thenThrownBy(() -> KgManifestCodec.parse("""
                knowledge-graphs:
                  domain:
                    description: no files here
                """)).isInstanceOf(KgManifestException.class).hasMessageContaining("files");
    }

    @Test void shouldRejectNonMappingDocument() {
        thenThrownBy(() -> KgManifestCodec.parse("- just\n- a\n- list\n"))
                .isInstanceOf(KgManifestException.class).hasMessageContaining("knowledge-graphs");
    }

    @Test void shouldRejectMissingKnowledgeGraphsKey() {
        thenThrownBy(() -> KgManifestCodec.parse("something-else: {}\n"))
                .isInstanceOf(KgManifestException.class).hasMessageContaining("knowledge-graphs");
    }

    @Test void shouldParseEmptyManifest() {
        then(KgManifestCodec.parse("knowledge-graphs: {}\n").knowledgeGraphs()).isEmpty();
        then(KgManifestCodec.parse("").knowledgeGraphs()).isEmpty();
    }

    @Test void shouldRenderInNestedForm() {
        var manifest = new KgManifest(new java.util.TreeMap<>(Map.of(
                "domain", new KgManifest.KgEntry(List.of("a.ttl", "https://example.org/b.ttl")))));

        var yaml = KgManifestCodec.render(manifest);

        then(yaml).contains("knowledge-graphs:").contains("domain:").contains("files:").contains("- a.ttl");
        // round-trip: what saveManifest writes, loadManifest reads back
        then(KgManifestCodec.parse(yaml)).isEqualTo(manifest);
    }
}
