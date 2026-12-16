package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.ToolArg;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.jena.query.ARQ;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.query.ResultSet;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFWriter;
import org.apache.jena.update.UpdateFactory;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The MCP tool surface. Every tool takes the caller's {@link McpConnection} first and
 * resolves sets only within that session's registry entry — foreign sets are invisible.
 */
@ApplicationScoped
public class KgTools {

    private final GraphFileStore store;
    private final SetRegistry registry;
    private final ChangeSink changeSink;
    private final ResourceRegistrar resourceRegistrar;

    @Inject
    public KgTools(GraphFileStore store, SetRegistry registry, ChangeSink changeSink,
                   ResourceRegistrar resourceRegistrar) {
        this.store = store;
        this.registry = registry;
        this.changeSink = changeSink;
        this.resourceRegistrar = resourceRegistrar;
    }

    /** Test-friendly constructor without change push or resource registration. */
    public KgTools(GraphFileStore store, SetRegistry registry) {
        this(store, registry, _ -> {}, (_conn, _set) -> {});
    }

    @Tool(description = "List the knowledge sets owned by this session")
    public String listSets(McpConnection conn) {
        return String.join("\n", registry.listSets(conn.id()));
    }

    @Tool(description = "Create a new knowledge set from graph files (paths relative to the data root)")
    public String createSet(McpConnection conn,
                            @ToolArg(description = "name of the set") String name,
                            @ToolArg(description = "graph files in the set") List<String> files) {
        var paths = files.stream().map(f -> store.root().resolve(f)).toList();
        var set = registry.createSet(conn.id(), name, store, paths);
        set.setChangeListener(changeSink::fileChanged);
        resourceRegistrar.register(conn, set);
        set.sync();
        return "created set '" + name + "' with " + files.size() + " file(s)";
    }

    @Tool(description = "List the files of a set")
    public String listFiles(McpConnection conn, @ToolArg(description = "set name") String set) {
        return registry.getSet(conn.id(), set)
                .map(ks -> ks.files().stream()
                        .map(p -> store.root().relativize(p).toString())
                        .sorted()
                        .reduce((a, b) -> a + "\n" + b)
                        .orElse("(empty)"))
                .orElse("no such set: " + set);
    }

    @Tool(description = "Read a raw Turtle file of a set")
    public String readFile(McpConnection conn,
                           @ToolArg(description = "set name") String set,
                           @ToolArg(description = "file in the set") String file) {
        var ks = registry.getSet(conn.id(), set);
        if (ks.isEmpty()) return "no such set: " + set;
        ks.get().sync();
        return store.load(store.root().resolve(file)).document().render();
    }

    private static final long QUERY_TIMEOUT_MS = 10_000;
    private static final int RESULT_CAP = 1_000;

    @Tool(description = "Run a read-only SPARQL query (SELECT/ASK/CONSTRUCT/DESCRIBE) against a set")
    public String sparql(McpConnection conn,
                         @ToolArg(description = "set name") String set,
                         @ToolArg(description = "SPARQL query") String query) {
        var ks = registry.getSet(conn.id(), set);
        if (ks.isEmpty()) return "no such set: " + set;
        try {
            UpdateFactory.create(query);
            return "read-only: UPDATE queries are not allowed";
        } catch (org.apache.jena.query.QueryParseException notAnUpdate) {
            // not an update — proceed as a read-only query
        }
        var q = QueryFactory.create(query);
        try (QueryExecution qe = org.apache.jena.query.QueryExecutionFactory.create(q, ks.get().toDataset())) {
            qe.getContext().set(ARQ.queryTimeout, QUERY_TIMEOUT_MS);
            if (q.isSelectType()) return formatSelect(qe.execSelect());
            if (q.isAskType()) return String.valueOf(qe.execAsk());
            Model m = q.isConstructType() ? qe.execConstruct() : qe.execDescribe();
            var out = new ByteArrayOutputStream();
            RDFWriter.source(m).lang(Lang.TURTLE).output(out);
            return out.toString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "query error: " + e.getMessage();
        }
    }

    private String formatSelect(ResultSet rs) {
        var sb = new StringBuilder();
        var vars = rs.getResultVars();
        sb.append(String.join(" | ", vars)).append('\n');
        var count = 0;
        while (rs.hasNext() && count < RESULT_CAP) {
            var row = rs.next();
            var cells = new java.util.ArrayList<String>();
            for (var v : vars) cells.add(String.valueOf(row.get(v)));
            sb.append(String.join(" | ", cells)).append('\n');
            count++;
        }
        if (rs.hasNext()) sb.append("... (truncated at ").append(RESULT_CAP).append(" rows)\n");
        return sb.toString();
    }

    @Tool(description = "Add a triple to a file of a set")
    public String addTriple(McpConnection conn,
                            @ToolArg(description = "set name") String set,
                            @ToolArg(description = "file in the set") String file,
                            @ToolArg(description = "subject term, e.g. ex:s or <https://...>") String subject,
                            @ToolArg(description = "predicate term") String predicate,
                            @ToolArg(description = "object term") String object) {
        var ks = registry.getSet(conn.id(), set);
        if (ks.isEmpty()) return "no such set: " + set;
        try {
            ks.get().addTriple(store.root().resolve(file), subject, predicate, object);
            return "ok";
        } catch (dev.kg.store.FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Remove a triple from a file of a set")
    public String removeTriple(McpConnection conn,
                               @ToolArg(description = "set name") String set,
                               @ToolArg(description = "file in the set") String file,
                               @ToolArg(description = "subject term") String subject,
                               @ToolArg(description = "predicate term") String predicate,
                               @ToolArg(description = "object term") String object) {
        var ks = registry.getSet(conn.id(), set);
        if (ks.isEmpty()) return "no such set: " + set;
        try {
            var removed = ks.get().removeTriple(store.root().resolve(file), subject, predicate, object);
            return removed ? "ok" : "not found";
        } catch (dev.kg.store.FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Canonicalize a Turtle file of a set: sort statement blocks and predicate-objects, normalize whitespace, keep comments")
    public String formatGraph(McpConnection conn,
                              @ToolArg(description = "set name") String set,
                              @ToolArg(description = "file in the set") String file,
                              @ToolArg(description = "predicate terms in priority order; 'a' is always first, the rest follow alphabetically", required = false) List<String> predicateOrder) {
        var ks = registry.getSet(conn.id(), set);
        if (ks.isEmpty()) return "no such set: " + set;
        try {
            ks.get().formatFile(store.root().resolve(file), predicateOrder == null ? List.of() : predicateOrder);
            return "ok";
        } catch (dev.kg.store.FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Append a comment line at the end of a Turtle file of a set")
    public String addComment(McpConnection conn,
                             @ToolArg(description = "set name") String set,
                             @ToolArg(description = "file in the set") String file,
                             @ToolArg(description = "comment text (without #)") String comment) {
        var ks = registry.getSet(conn.id(), set);
        if (ks.isEmpty()) return "no such set: " + set;
        try {
            ks.get().addComment(store.root().resolve(file), comment);
            return "ok";
        } catch (dev.kg.store.FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Validate a Turtle file of a set: parses it and reports statement/prefix counts, or the parse error")
    public String validateGraph(McpConnection conn,
                                @ToolArg(description = "set name") String set,
                                @ToolArg(description = "file in the set") String file) {
        var ks = registry.getSet(conn.id(), set);
        if (ks.isEmpty()) return "no such set: " + set;
        try {
            ks.get().sync();
            var doc = store.load(store.root().resolve(file)).document();
            return "valid: " + doc.statements().size() + " statement(s), " + doc.directives().size() + " directive(s)";
        } catch (dev.kg.turtle.TurtleParseException e) {
            return "invalid: " + e.getMessage();
        }
    }
}
