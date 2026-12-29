package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.ResourceTemplate;
import io.quarkiverse.mcp.server.ResourceTemplateArg;
import io.quarkiverse.mcp.server.TextResourceContents;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Exposes each file of a session's set as an MCP resource, so clients can read the
 * raw Turtle directly and subscribe to {@code resources/updated} for change push.
 */
@ApplicationScoped
@SuppressWarnings("unused") // wired reflectively by the MCP runtime via @ResourceTemplate
public class KgResources {

    private final GraphFileStore store;
    private final DatasetRegistry registry;

    @Inject
    public KgResources(GraphFileStore store, DatasetRegistry registry) {
        this.store = store;
        this.registry = registry;
    }

    @ResourceTemplate(uriTemplate = "kg://set/{set}/file/{file}", name = "graph-file",
            description = "Raw Turtle content of a graph file in a set", mimeType = "text/turtle")
    public TextResourceContents readFile(McpConnection conn,
                                         @ResourceTemplateArg(name = "set") String set,
                                         @ResourceTemplateArg(name = "file") String file) {
        var knowledgeSet = registry.getDataset(conn.id(), set);
        if (knowledgeSet.isEmpty()) throw new IllegalArgumentException("no such set: " + set);
        knowledgeSet.get().sync();
        var text = store.load(store.root().resolve(file)).document().render();
        return TextResourceContents.create("kg://set/" + set + "/file/" + file, text);
    }
}
