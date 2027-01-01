package dev.kg.mcp;

import dev.kg.store.FileConflictException;
import dev.kg.store.GraphFileStore;
import dev.kg.store.RemoteFetchException;
import dev.kg.store.RemoteFile;
import dev.kg.turtle.TurtleParseException;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.ToolArg;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.jena.query.ARQ;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.query.QueryParseException;
import org.apache.jena.query.ResultSet;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFWriter;
import org.apache.jena.update.UpdateFactory;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static java.nio.file.Files.exists;
import static java.nio.file.Files.writeString;

/**
 * The MCP tool surface. Every tool takes the caller's {@link McpConnection} first and
 * resolves sets only within that session's registry entry — foreign sets are invisible.
 */
@ApplicationScoped
public class KgTools {

    private final GraphFileStore store;
    private final DatasetRegistry registry;
    private final ChangeSink changeSink;
    private final ResourceRegistrar resourceRegistrar;

    @Inject
    public KgTools(GraphFileStore store, DatasetRegistry registry, ChangeSink changeSink,
                   ResourceRegistrar resourceRegistrar) {
        this.store = store;
        this.registry = registry;
        this.changeSink = changeSink;
        this.resourceRegistrar = resourceRegistrar;
    }

    /** Test-friendly constructor without change push or resource registration. */
    @SuppressWarnings("unused")
    public KgTools(GraphFileStore store, DatasetRegistry registry) {
        this(store, registry, _ -> {}, (_conn, _set) -> {});
    }

    /**
     * Runs a tool body, converting unexpected exceptions into a readable tool result
     * (exception class + message, plus the stack trace when {@code KG_MCP_DEBUG=true})
     * and appending them to the server log (when {@code KG_MCP_LOG_ENABLED=true}).
     * Over stdio the client would otherwise only see a bare "Internal error", because
     * the MCP framework logs tool exceptions to stderr, which the stdio transport discards.
     */
    private static String guard(String tool, Supplier<String> body) {
        try {
            return body.get();
        } catch (Throwable t) {
            KgErrorLog.log(tool, t);
            var message = "error in " + tool + ": " + t.getClass().getName()
                    + (t.getMessage() != null ? ": " + t.getMessage() : "");
            if (KgErrorLog.debug()) message += "\n" + KgErrorLog.stackTrace(t);
            return message;
        }
    }

    @Tool(description = "List the datasets loaded by this session")
    public String listDatasets(McpConnection conn) {
        return guard("listDatasets", () -> listDatasets$impl(conn));
    }

    private String listDatasets$impl(McpConnection conn) {
        return String.join("\n", registry.listDatasets(conn.id()));
    }

    static boolean isUrl(String file) {
        return file.startsWith("http://") || file.startsWith("https://");
    }

    /**
     * Resolves a file argument to an absolute path: data-root-relative first, then as
     * given (absolute or working-directory-relative, e.g. {@code ../other/file.ttl}).
     * Falls back to the data-root-relative path when neither exists, so error messages
     * name the file as the caller wrote it.
     */
    private Path resolveFile(String file) {
        var inRoot = store.root().resolve(file).toAbsolutePath().normalize();
        if (exists(inRoot)) return inRoot;
        var asGiven = Path.of(file).toAbsolutePath().normalize();
        if (exists(asGiven)) return asGiven;
        return inRoot;
    }

    /** Remote files are read-only; returns the rejection message for a URL, null otherwise. */
    private static String readOnlyIfUrl(String file) {
        return isUrl(file) ? "read-only: cannot modify remote file " + file : null;
    }

    @Tool(description = "Create (load) a new dataset from graph files (paths relative to the data root, or http(s) URLs for read-only remote files)")
    public String loadDataset(McpConnection conn,
                            @ToolArg(description = "name of the dataset") String name,
                            @ToolArg(description = "graph files in the dataset: paths relative to the data root (absolute or ../-style paths also work) or http(s) URLs") List<String> files) {
        return guard("loadDataset", () -> loadDataset$impl(conn, name, files));
    }

    private String loadDataset$impl(McpConnection conn, String name, List<String> files) {
        var paths = new ArrayList<Path>();
        for (var file : files) {
            if (isUrl(file)) continue;
            var path = resolveFile(file);
            if (!exists(path)) return "no such file: " + file;
            paths.add(path);
        }
        var dataset = registry.createDataset(conn.id(), name, store, paths);
        for (var url : files) {
            if (!isUrl(url)) continue;
            try {
                dataset.addRemote(url);
            } catch (RemoteFetchException e) {
                registry.unloadDataset(conn.id(), name);
                return "error: " + e.getMessage();
            }
        }
        dataset.setChangeListener(changeSink::fileChanged);
        resourceRegistrar.register(conn, dataset);
        try {
            dataset.sync();
        } catch (TurtleParseException e) {
            registry.unloadDataset(conn.id(), name);
            return "invalid turtle in dataset '" + name + "': " + e.getMessage();
        }
        return "loaded dataset '" + name + "' with " + files.size() + " file(s)";
    }

    @Tool(description = "Unload a dataset from this session (files on disk are untouched)")
    public String unloadDataset(McpConnection conn,
                               @ToolArg(description = "dataset name") String dataset) {
        return guard("unloadDataset", () -> unloadDataset$impl(conn, dataset));
    }

    private String unloadDataset$impl(McpConnection conn, String dataset) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        for (var file : knowledgeSet.get().files()) resourceRegistrar.unregisterFile(knowledgeSet.get(), file);
        registry.unloadDataset(conn.id(), dataset);
        resourceRegistrar.notifyListChanged(conn);
        return "unloaded dataset '" + dataset + "'";
    }

    @Tool(description = "Load an existing data-root file or a remote http(s) URL (read-only) into a dataset")
    public String loadFile(McpConnection conn,
                           @ToolArg(description = "dataset name") String dataset,
                           @ToolArg(description = "file path relative to the data root, or http(s) URL of a remote Turtle file") String file) {
        return guard("loadFile", () -> loadFile$impl(conn, dataset, file));
    }

    private String loadFile$impl(McpConnection conn, String dataset, String file) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        if (isUrl(file)) {
            try {
                knowledgeSet.get().addRemote(file);
            } catch (RemoteFetchException e) {
                return "error: " + e.getMessage();
            }
            resourceRegistrar.notifyListChanged(conn);
            return "ok";
        }
        var path = resolveFile(file);
        if (!exists(path)) return "no such file: " + file;
        knowledgeSet.get().loadFile(path);
        resourceRegistrar.registerFile(conn, knowledgeSet.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "Unload a file from a dataset (the file stays on disk; a remote URL is simply forgotten)")
    public String unloadFile(McpConnection conn,
                             @ToolArg(description = "dataset name") String dataset,
                             @ToolArg(description = "file path relative to the data root, or http(s) URL of a remote file") String file) {
        return guard("unloadFile", () -> unloadFile$impl(conn, dataset, file));
    }

    private String unloadFile$impl(McpConnection conn, String dataset, String file) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        if (isUrl(file)) {
            if (knowledgeSet.get().remote(file).isEmpty()) return "no such file: " + file;
            knowledgeSet.get().unloadRemote(file);
            resourceRegistrar.notifyListChanged(conn);
            return "ok";
        }
        var path = resolveFile(file);
        knowledgeSet.get().unloadFile(path);
        resourceRegistrar.unregisterFile(knowledgeSet.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "Create a new empty Turtle file in the data root and load it into a dataset")
    public String createFile(McpConnection conn,
                             @ToolArg(description = "dataset name") String dataset,
                             @ToolArg(description = "file path relative to the data root") String file) {
        return guard("createFile", () -> createFile$impl(conn, dataset, file));
    }

    private String createFile$impl(McpConnection conn, String dataset, String file) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        var path = resolveFile(file);
        if (exists(path)) return "already exists: " + file;
        try {
            writeString(path, "");
            store.clearDeletedMarker(path);
        } catch (java.io.IOException e) {
            return "error: " + e.getMessage();
        }
        knowledgeSet.get().loadFile(path);
        resourceRegistrar.registerFile(conn, knowledgeSet.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "Delete a file from disk (writes a tombstone marker) and unload it from the dataset")
    public String removeFile(McpConnection conn,
                             @ToolArg(description = "dataset name") String dataset,
                             @ToolArg(description = "file path relative to the data root") String file) {
        return guard("removeFile", () -> removeFile$impl(conn, dataset, file));
    }

    private String removeFile$impl(McpConnection conn, String dataset, String file) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        var path = resolveFile(file);
        try {
            knowledgeSet.get().removeFile(path, conn.id());
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
        resourceRegistrar.unregisterFile(knowledgeSet.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "List the files of a dataset")
    public String listFiles(McpConnection conn, @ToolArg(description = "dataset name") String dataset) {
        return guard("listFiles", () -> listFiles$impl(conn, dataset));
    }

    private String listFiles$impl(McpConnection conn, String dataset) {
        return registry.getDataset(conn.id(), dataset)
                .map(knowledgeSet -> {
                    var names = new ArrayList<String>();
                    knowledgeSet.files().stream()
                            .map(p -> store.root().toAbsolutePath().normalize().relativize(p).toString())
                            .forEach(names::add);
                    knowledgeSet.remotes().stream().map(r -> r.uri().toString()).forEach(names::add);
                    return names.stream().sorted()
                            .reduce((a, b) -> a + "\n" + b)
                            .orElse("(empty)");
                })
                .orElse("no such dataset: " + dataset);
    }

    @Tool(description = "Read a raw Turtle file of a dataset (local path relative to the data root, or http(s) URL of a remote file)")
    public String readFile(McpConnection conn,
                           @ToolArg(description = "dataset name") String dataset,
                           @ToolArg(description = "file in the dataset: relative path or http(s) URL") String file) {
        return guard("readFile", () -> readFile$impl(conn, dataset, file));
    }

    private String readFile$impl(McpConnection conn, String dataset, String file) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        if (isUrl(file)) {
            return knowledgeSet.get().remote(file)
                    .map(r -> r.document().render())
                    .orElse("no such file: " + file);
        }
        knowledgeSet.get().sync();
        return store.load(resolveFile(file)).document().render();
    }

    private static final long QUERY_TIMEOUT_MS = 10_000;
    private static final int RESULT_CAP = 1_000;

    @Tool(description = "Run a SPARQL query or UPDATE against a dataset. SELECT/ASK/CONSTRUCT/DESCRIBE are read-only; UPDATEs are replayed through the formatting-preserving tree mutations (removals from the file holding the triple, additions to the file holding the subject, else the first file)")
    public String sparql(McpConnection conn,
                         @ToolArg(description = "dataset name") String dataset,
                         @ToolArg(description = "SPARQL query or update") String query) {
        return guard("sparql", () -> sparql$impl(conn, dataset, query));
    }

    private String sparql$impl(McpConnection conn, String dataset, String query) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        try {
            UpdateFactory.create(query);
            try {
                var outcome = knowledgeSet.get().applyUpdate(query);
                return "ok: +" + outcome.added() + " / -" + outcome.removed() + " triples";
            } catch (FileConflictException e) {
                return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
            } catch (Exception e) {
                return "update error: " + e.getMessage();
            }
        } catch (QueryParseException notAnUpdate) {
            // not an update — fall through to query parsing
        }
        Query parsedQuery;
        try {
            parsedQuery = QueryFactory.create(query);
        } catch (QueryParseException e) {
            return "query error: " + e.getMessage();
        }
        try (QueryExecution execution = QueryExecutionFactory.create(parsedQuery, knowledgeSet.get().toDataset())) {
            execution.getContext().set(ARQ.queryTimeout, QUERY_TIMEOUT_MS);
            if (parsedQuery.isSelectType()) return formatSelect(execution.execSelect());
            if (parsedQuery.isAskType()) return String.valueOf(execution.execAsk());
            Model m = parsedQuery.isConstructType() ? execution.execConstruct() : execution.execDescribe();
            var out = new ByteArrayOutputStream();
            RDFWriter.source(m).lang(Lang.TURTLE).output(out);
            return out.toString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "query error: " + e.getMessage();
        }
    }

    private String formatSelect(ResultSet results) {
        var out = new StringBuilder();
        var vars = results.getResultVars();
        out.append(String.join(" | ", vars)).append('\n');
        var count = 0;
        while (results.hasNext() && count < RESULT_CAP) {
            var row = results.next();
            var cells = new ArrayList<String>();
            for (var resultVar : vars) cells.add(String.valueOf(row.get(resultVar)));
            out.append(String.join(" | ", cells)).append('\n');
            count++;
        }
        if (results.hasNext()) out.append("... (truncated at ").append(RESULT_CAP).append(" rows)\n");
        return out.toString();
    }

    @Tool(description = "Add a triple to a file of a dataset")
    public String addTriple(McpConnection conn,
                            @ToolArg(description = "dataset name") String dataset,
                            @ToolArg(description = "file in the dataset") String file,
                            @ToolArg(description = "subject term, e.g. ex:s or <https://...>") String subject,
                            @ToolArg(description = "predicate term") String predicate,
                            @ToolArg(description = "object term") String object) {
        return guard("addTriple", () -> addTriple$impl(conn, dataset, file, subject, predicate, object));
    }

    private String addTriple$impl(McpConnection conn, String dataset, String file, String subject, String predicate, String object) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        try {
            knowledgeSet.get().addTriple(resolveFile(file), subject, predicate, object);
            return "ok";
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Remove a triple from a file of a dataset")
    public String removeTriple(McpConnection conn,
                               @ToolArg(description = "dataset name") String dataset,
                               @ToolArg(description = "file in the dataset") String file,
                               @ToolArg(description = "subject term") String subject,
                               @ToolArg(description = "predicate term") String predicate,
                               @ToolArg(description = "object term") String object) {
        return guard("removeTriple", () -> removeTriple$impl(conn, dataset, file, subject, predicate, object));
    }

    private String removeTriple$impl(McpConnection conn, String dataset, String file, String subject, String predicate, String object) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        try {
            var removed = knowledgeSet.get().removeTriple(resolveFile(file), subject, predicate, object);
            return removed ? "ok" : "not found";
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Canonicalize a Turtle file of a dataset: sort statement blocks and predicate-objects, normalize whitespace, keep comments")
    public String formatGraph(McpConnection conn,
                              @ToolArg(description = "dataset name") String dataset,
                              @ToolArg(description = "file in the dataset") String file,
                              @ToolArg(description = "predicate terms in priority order; 'a' is always first, the rest follow alphabetically", required = false) List<String> predicateOrder) {
        return guard("formatGraph", () -> formatGraph$impl(conn, dataset, file, predicateOrder));
    }

    private String formatGraph$impl(McpConnection conn, String dataset, String file, List<String> predicateOrder) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        try {
            knowledgeSet.get().formatFile(resolveFile(file), predicateOrder == null ? List.of() : predicateOrder);
            return "ok";
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Append a comment line at the end of a Turtle file of a dataset")
    public String addComment(McpConnection conn,
                             @ToolArg(description = "dataset name") String dataset,
                             @ToolArg(description = "file in the dataset") String file,
                             @ToolArg(description = "comment text (without #)") String comment) {
        return guard("addComment", () -> addComment$impl(conn, dataset, file, comment));
    }

    private String addComment$impl(McpConnection conn, String dataset, String file, String comment) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        try {
            knowledgeSet.get().addComment(resolveFile(file), comment);
            return "ok";
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Validate a Turtle file of a dataset: parses it and reports statement/prefix counts, or the parse error")
    public String validateGraph(McpConnection conn,
                                @ToolArg(description = "dataset name") String dataset,
                                @ToolArg(description = "file in the dataset") String file) {
        return guard("validateGraph", () -> validateGraph$impl(conn, dataset, file));
    }

    private String validateGraph$impl(McpConnection conn, String dataset, String file) {
        var knowledgeSet = registry.getDataset(conn.id(), dataset);
        if (knowledgeSet.isEmpty()) return "no such dataset: " + dataset;
        try {
            if (isUrl(file)) {
                var doc = knowledgeSet.get().remote(file)
                        .map(RemoteFile::document)
                        .orElseThrow(() -> new TurtleParseException("no such file: " + file));
                return "valid: " + doc.statements().size() + " statement(s), " + doc.directives().size() + " directive(s)";
            }
            knowledgeSet.get().sync();
            var doc = store.load(resolveFile(file)).document();
            return "valid: " + doc.statements().size() + " statement(s), " + doc.directives().size() + " directive(s)";
        } catch (TurtleParseException e) {
            return "invalid: " + e.getMessage();
        }
    }
}
