package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.ResourceTemplate;
import io.quarkiverse.mcp.server.ResourceTemplateArg;
import io.quarkiverse.mcp.server.TextResourceContents;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Exposes each file of a session's kg as an MCP resource, so clients can read the
 * raw Turtle directly and subscribe to {@code resources/updated} for change push.
 */
@ApplicationScoped
@SuppressWarnings("unused") // wired reflectively by the MCP runtime via @ResourceTemplate
public class KgResources {

    private final GraphFileStore store;
    private final KgRegistry registry;

    @Inject
    public KgResources(GraphFileStore store, KgRegistry registry) {
        this.store = store;
        this.registry = registry;
    }

    @ResourceTemplate(uriTemplate = "kg://{kg}/file/{file}", name = "graph-file",
            description = "Raw Turtle content of a graph file in a kg", mimeType = "text/turtle")
    public TextResourceContents readFile(McpConnection conn,
                                         @ResourceTemplateArg(name = "kg") String kg,
                                         @ResourceTemplateArg(name = "file") String file) {
        var knowledgeSet = registry.getKg(conn.id(), kg);
        if (knowledgeSet.isEmpty()) throw new IllegalArgumentException("no such kg: " + kg);
        knowledgeSet.get().sync();
        var text = store.load(store.root().resolve(file)).document().render();
        return TextResourceContents.create("kg://" + kg + "/file/" + file, text);
    }
}
