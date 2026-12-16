package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import io.quarkiverse.mcp.server.runtime.ConnectionManager;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;

/**
 * Broadcasts {@code notifications/resources/updated} to every MCP session that has
 * the changed file in one of its sets. Cross-process changes are picked up when any
 * session next syncs the file.
 */
@ApplicationScoped
public class ChangeNotifier implements ChangeSink {

    private final ConnectionManager connections;
    private final SetRegistry registry;
    private final GraphFileStore store;

    @Inject
    public ChangeNotifier(ConnectionManager connections, SetRegistry registry, GraphFileStore store) {
        this.connections = connections;
        this.registry = registry;
        this.store = store;
    }

    @Override
    public void fileChanged(Path file) {
        var relative = store.root().toAbsolutePath().normalize()
                .relativize(file.toAbsolutePath().normalize()).toString();
        for (var entry : registry.sessionsAndSetsUsingFile(file).entrySet()) {
            var connection = connections.get(entry.getKey());
            if (connection == null) continue;
            for (var set : entry.getValue()) {
                var uri = "kg://set/" + set + "/file/" + relative;
                connection.send(new JsonObject()
                        .put("jsonrpc", "2.0")
                        .put("method", "notifications/resources/updated")
                        .put("params", new JsonObject().put("uri", uri)));
            }
        }
    }
}
