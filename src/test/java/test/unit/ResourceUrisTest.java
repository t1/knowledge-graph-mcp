package test.unit;

import dev.kg.mcp.ResourceUris;
import dev.kg.mcp.DatasetRegistry;
import dev.kg.store.GraphFileStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ResourceUrisTest {

    @TempDir
    Path dir;

    @Test
    void uriRoundTripsThroughVisibility() {
        var store = new GraphFileStore(dir);
        var registry = new DatasetRegistry();
        var file = dir.resolve("a.ttl");
        registry.createDataset("session-a", "work", store, List.of(file));
        registry.createDataset("session-b", "other", store, List.of(dir.resolve("b.ttl")));

        var uri = ResourceUris.forFile("work", store, file);

        assertThat(uri).isEqualTo("kg://set/work/file/a.ttl");
        assertThat(ResourceUris.isVisibleTo(registry, store, "session-a", uri)).isTrue();
        assertThat(ResourceUris.isVisibleTo(registry, store, "session-b", uri)).isFalse();
        assertThat(ResourceUris.isVisibleTo(registry, store, "session-a", "kg://set/nope/file/a.ttl")).isFalse();
        assertThat(ResourceUris.isVisibleTo(registry, store, "session-a", "not-a-kg-uri")).isTrue();
        assertThat(ResourceUris.isVisibleTo(registry, store, "session-a", "skill://knowledge-graph/SKILL.md")).isTrue();
    }
}
