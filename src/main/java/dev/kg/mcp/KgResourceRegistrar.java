package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import dev.kg.store.KnowledgeDataset;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.ResourceManager;
import io.quarkiverse.mcp.server.ResourceResponse;
import io.quarkiverse.mcp.server.TextResourceContents;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;

/**
 * Registers one concrete resource per file of a set (uri {@code kg://set/<set>/file/<file>})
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
    public void register(McpConnection conn, KnowledgeDataset dataset) {
        for (var file : dataset.files()) registerFile(conn, dataset, file);
        resourceManager.notifyListChanged(c -> c.id().equals(conn.id()));
    }

    @SuppressWarnings("unused")
    public void registerFile(McpConnection conn, KnowledgeDataset dataset, Path file) {
        var uri = ResourceUris.forFile(dataset.name(), store, file);
        resourceManager.newResource(uri)
                .setUri(uri)
                .setTitle("graph-file")
                .setDescription("Raw Turtle content of " + file.getFileName())
                .setMimeType("text/turtle")
                .setHandler(_args -> {
                    dataset.sync();
                    return new ResourceResponse(
                            TextResourceContents.create(uri, store.load(file).document().render()));
                })
                .register();
    }

    public void unregisterFile(KnowledgeDataset dataset, Path file) {
        resourceManager.removeResource(ResourceUris.forFile(dataset.name(), store, file));
    }

    public void notifyListChanged(McpConnection conn) {
        resourceManager.notifyListChanged(c -> c.id().equals(conn.id()));
    }
}
