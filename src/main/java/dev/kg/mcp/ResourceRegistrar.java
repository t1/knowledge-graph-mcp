package dev.kg.mcp;

import dev.kg.store.KnowledgeDataset;
import io.quarkiverse.mcp.server.McpConnection;

import java.nio.file.Path;

/** Registers the concrete MCP resources of a dataset. */
public interface ResourceRegistrar {

    void register(McpConnection conn, KnowledgeDataset dataset);

    default void registerFile(McpConnection conn, KnowledgeDataset dataset, Path file) {
    }

    default void unregisterFile(KnowledgeDataset dataset, Path file) {
    }

    default void notifyListChanged(McpConnection conn) {
    }
}
