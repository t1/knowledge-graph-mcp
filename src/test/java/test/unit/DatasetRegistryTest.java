package test.unit;

import dev.kg.store.GraphFileStore;
import dev.kg.mcp.DatasetRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.BDDAssertions.then;

class DatasetRegistryTest {

    @TempDir Path dir;

    @Test void shouldCreateAndListSetsPerSession() {
        var registry = new DatasetRegistry();
        var store = new GraphFileStore(dir);

        registry.createDataset("session-a", "work", store, List.of());

        then(registry.listDatasets("session-a")).containsExactly("work");
        then(registry.listDatasets("session-b")).isEmpty();
    }

    @Test void shouldIsolateSetsBetweenSessions() {
        var registry = new DatasetRegistry();
        var store = new GraphFileStore(dir);
        registry.createDataset("session-a", "work", store, List.of());

        then(registry.getDataset("session-b", "work")).isEmpty();
        then(registry.getDataset("session-a", "work")).isPresent();
        then(registry.getDataset("session-a", "nope")).isEmpty();
    }

    @Test void shouldFindSessionsAndSetsUsingFile() {
        var registry = new DatasetRegistry();
        var store = new GraphFileStore(dir);
        var shared = dir.resolve("shared.ttl");
        registry.createDataset("session-a", "work", store, List.of(shared));
        registry.createDataset("session-a", "other", store, List.of(shared));
        registry.createDataset("session-b", "work", store, List.of(shared));
        registry.createDataset("session-c", "work", store, List.of(dir.resolve("solo.ttl")));

        var result = registry.sessionsAndDatasetsUsingFile(shared);

        then(result).isEqualTo(Map.of(
                "session-a", List.of("other", "work"),
                "session-b", List.of("work")));
    }
}
