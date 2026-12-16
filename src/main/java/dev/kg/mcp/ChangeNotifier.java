package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import io.quarkiverse.mcp.server.runtime.ConnectionManager;
import io.quarkiverse.mcp.server.runtime.ResourceSubscriptions;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;

/**
 * Sends {@code notifications/resources/updated} to every MCP session that subscribed
 * to a changed resource. Cross-process changes are picked up when any session next syncs.
 */
@ApplicationScoped
public class ChangeNotifier implements ChangeSink {

    private final ConnectionManager connections;
    private final ResourceSubscriptions subscriptions;
    private final DatasetRegistry registry;
    private final GraphFileStore store;

    @Inject
    public ChangeNotifier(ConnectionManager connections, ResourceSubscriptions subscriptions,
                          DatasetRegistry registry, GraphFileStore store) {
        this.connections = connections;
        this.subscriptions = subscriptions;
        this.registry = registry;
        this.store = store;
    }

    @Override
    public void fileChanged(Path file) {
        for (var entry : registry.sessionsAndDatasetsUsingFile(file).entrySet()) {
            for (var set : entry.getValue()) {
                var uri = ResourceUris.forFile(set, store, file);
                if (!subscriptions.subscribers(uri).contains(entry.getKey())) continue;
                var connection = connections.get(entry.getKey());
                if (connection == null) continue;
                connection.send(new JsonObject()
                        .put("jsonrpc", "2.0")
                        .put("method", "notifications/resources/updated")
                        .put("params", new JsonObject().put("uri", uri)));
            }
        }
    }
}
