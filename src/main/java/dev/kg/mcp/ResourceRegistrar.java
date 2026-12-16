package dev.kg.mcp;

import dev.kg.store.KnowledgeSet;
import io.quarkiverse.mcp.server.McpConnection;

/** Registers the concrete MCP resources of a newly created set. */
public interface ResourceRegistrar {

    void register(McpConnection conn, KnowledgeSet set);
}
