package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.ResourceFilter;
import io.quarkiverse.mcp.server.ResourceManager;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Hides resources of foreign sessions from resources/list: a kg:// URI is listed
 * only for connections whose session owns that kg and file.
 */
@ApplicationScoped
public class KgResourceFilter implements ResourceFilter {

    private final KgRegistry registry;
    private final GraphFileStore store;

    @Inject
    public KgResourceFilter(KgRegistry registry, GraphFileStore store) {
        this.registry = registry;
        this.store = store;
    }

    @Override
    public boolean test(ResourceManager.ResourceInfo info, McpConnection conn) {
        return ResourceUris.isVisibleTo(registry, store, conn.id(), info.uri());
    }
}
