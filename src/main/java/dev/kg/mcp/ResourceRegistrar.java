package dev.kg.mcp;

import dev.kg.store.KnowledgeGraph;
import io.quarkiverse.mcp.server.McpConnection;

import java.nio.file.Path;

/** Registers the concrete MCP resources of a kg. */
public interface ResourceRegistrar {

    void register(McpConnection conn, KnowledgeGraph kg);

    default void registerFile(McpConnection conn, KnowledgeGraph kg, Path file) {
    }

    default void unregisterFile(KnowledgeGraph kg, Path file) {
    }

    default void notifyListChanged(McpConnection conn) {
    }
}
