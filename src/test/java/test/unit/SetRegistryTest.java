package test.unit;

import dev.kg.store.GraphFileStore;
import dev.kg.mcp.SetRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.BDDAssertions.then;

class SetRegistryTest {

    @TempDir Path dir;

    @Test void shouldCreateAndListSetsPerSession() {
        var registry = new SetRegistry();
        var store = new GraphFileStore(dir);

        registry.createSet("session-a", "work", store, List.of());

        then(registry.listSets("session-a")).containsExactly("work");
        then(registry.listSets("session-b")).isEmpty();
    }

    @Test void shouldIsolateSetsBetweenSessions() {
        var registry = new SetRegistry();
        var store = new GraphFileStore(dir);
        registry.createSet("session-a", "work", store, List.of());

        then(registry.getSet("session-b", "work")).isEmpty();
        then(registry.getSet("session-a", "work")).isPresent();
        then(registry.getSet("session-a", "nope")).isEmpty();
    }
}
