package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import dev.kg.store.KnowledgeGraph;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.ResourceManager;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.TextResourceContents;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;

/**
 * Registers one concrete resource per file of a kg (uri {@code kg://<kg>/file/<file>})
 * so clients can list and subscribe to it, then announces the list change.
 */
@ApplicationScoped
public class KgResourceRegistrar implements ResourceRegistrar {

    private final ResourceManager resourceManager;
    private final GraphFileStore store;

    @Inject
    public KgResourceRegistrar(ResourceManager resourceManager, GraphFileStore store) {
        this.resourceManager = resourceManager;
        this.store = store;
    }

    @Override
    public void register(McpConnection conn, KnowledgeGraph kg) {
        for (var file : kg.files()) registerFile(conn, kg, file);
        resourceManager.notifyListChanged(c -> c.id().equals(conn.id()));
    }

    public void registerFile(McpConnection conn, KnowledgeGraph kg, Path file) {
        var uri = ResourceUris.forFile(kg.name(), store, file);
        resourceManager.newResource(uri)
                .setUri(uri)
                .setTitle("graph-file")
                .setDescription("Raw Turtle content of " + file.getFileName())
                .setMimeType("text/turtle")
                .setHandler(_args -> {
                    kg.sync();
                    return new ResourceResponse(
                            TextResourceContents.create(uri, store.load(file).document().render()));
                })
                .register();
    }

    public void unregisterFile(KnowledgeGraph kg, Path file) {
        resourceManager.removeResource(ResourceUris.forFile(kg.name(), store, file));
    }

    public void notifyListChanged(McpConnection conn) {
        resourceManager.notifyListChanged(c -> c.id().equals(conn.id()));
    }
}
