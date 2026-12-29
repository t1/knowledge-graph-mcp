package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import dev.kg.store.RemoteFile;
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
import java.util.List;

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

    @Tool(description = "List the datasets loaded by this session")
    public String listDatasets(McpConnection conn) {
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
    private java.nio.file.Path resolveFile(String file) {
        var inRoot = store.root().resolve(file).toAbsolutePath().normalize();
        if (java.nio.file.Files.exists(inRoot)) return inRoot;
        var asGiven = java.nio.file.Path.of(file).toAbsolutePath().normalize();
        if (java.nio.file.Files.exists(asGiven)) return asGiven;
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
        var paths = new java.util.ArrayList<java.nio.file.Path>();
        for (var f : files) {
            if (isUrl(f)) continue;
            var path = resolveFile(f);
            if (!java.nio.file.Files.exists(path)) return "no such file: " + f;
            paths.add(path);
        }
        var dataset = registry.createDataset(conn.id(), name, store, paths);
        for (var file : files) {
            if (!isUrl(file)) continue;
            try {
                dataset.addRemote(file);
            } catch (dev.kg.store.RemoteFetchException e) {
                registry.unloadDataset(conn.id(), name);
                return "error: " + e.getMessage();
            }
        }
        dataset.setChangeListener(changeSink::fileChanged);
        resourceRegistrar.register(conn, dataset);
        try {
            dataset.sync();
        } catch (dev.kg.turtle.TurtleParseException e) {
            registry.unloadDataset(conn.id(), name);
            return "invalid turtle in dataset '" + name + "': " + e.getMessage();
        }
        return "loaded dataset '" + name + "' with " + files.size() + " file(s)";
    }

    @Tool(description = "Unload a dataset from this session (files on disk are untouched)")
    public String unloadDataset(McpConnection conn,
                               @ToolArg(description = "dataset name") String dataset) {
        var ds = registry.getDataset(conn.id(), dataset);
        if (ds.isEmpty()) return "no such dataset: " + dataset;
        for (var file : ds.get().files()) resourceRegistrar.unregisterFile(ds.get(), file);
        registry.unloadDataset(conn.id(), dataset);
        resourceRegistrar.notifyListChanged(conn);
        return "unloaded dataset '" + dataset + "'";
    }

    @Tool(description = "Load an existing data-root file or a remote http(s) URL (read-only) into a dataset")
    public String loadFile(McpConnection conn,
                           @ToolArg(description = "dataset name") String dataset,
                           @ToolArg(description = "file path relative to the data root, or http(s) URL of a remote Turtle file") String file) {
        var ds = registry.getDataset(conn.id(), dataset);
        if (ds.isEmpty()) return "no such dataset: " + dataset;
        if (isUrl(file)) {
            try {
                ds.get().addRemote(file);
            } catch (dev.kg.store.RemoteFetchException e) {
                return "error: " + e.getMessage();
            }
            resourceRegistrar.notifyListChanged(conn);
            return "ok";
        }
        var path = resolveFile(file);
        if (!java.nio.file.Files.exists(path)) return "no such file: " + file;
        ds.get().loadFile(path);
        resourceRegistrar.registerFile(conn, ds.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "Unload a file from a dataset (the file stays on disk; a remote URL is simply forgotten)")
    public String unloadFile(McpConnection conn,
                             @ToolArg(description = "dataset name") String dataset,
                             @ToolArg(description = "file path relative to the data root, or http(s) URL of a remote file") String file) {
        var ds = registry.getDataset(conn.id(), dataset);
        if (ds.isEmpty()) return "no such dataset: " + dataset;
        if (isUrl(file)) {
            if (ds.get().remote(file).isEmpty()) return "no such file: " + file;
            ds.get().unloadRemote(file);
            resourceRegistrar.notifyListChanged(conn);
            return "ok";
        }
        var path = resolveFile(file);
        ds.get().unloadFile(path);
        resourceRegistrar.unregisterFile(ds.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "Create a new empty Turtle file in the data root and load it into a dataset")
    public String createFile(McpConnection conn,
                             @ToolArg(description = "dataset name") String dataset,
                             @ToolArg(description = "file path relative to the data root") String file) {
        var ds = registry.getDataset(conn.id(), dataset);
        if (ds.isEmpty()) return "no such dataset: " + dataset;
        var path = resolveFile(file);
        if (java.nio.file.Files.exists(path)) return "already exists: " + file;
        try {
            java.nio.file.Files.writeString(path, "");
            store.clearDeletedMarker(path);
        } catch (java.io.IOException e) {
            return "error: " + e.getMessage();
        }
        ds.get().loadFile(path);
        resourceRegistrar.registerFile(conn, ds.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "Delete a file from disk (writes a tombstone marker) and unload it from the dataset")
    public String removeFile(McpConnection conn,
                             @ToolArg(description = "dataset name") String dataset,
                             @ToolArg(description = "file path relative to the data root") String file) {
        var ds = registry.getDataset(conn.id(), dataset);
        if (ds.isEmpty()) return "no such dataset: " + dataset;
        var ro = readOnlyIfUrl(file);
        if (ro != null) return ro;
        var path = resolveFile(file);
        try {
            ds.get().removeFile(path, conn.id());
        } catch (dev.kg.store.FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
        resourceRegistrar.unregisterFile(ds.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "List the files of a dataset")
    public String listFiles(McpConnection conn, @ToolArg(description = "dataset name") String dataset) {
        return registry.getDataset(conn.id(), dataset)
                .map(ks -> {
                    var names = new java.util.ArrayList<String>();
                    ks.files().stream()
                            .map(p -> store.root().toAbsolutePath().normalize().relativize(p).toString())
                            .forEach(names::add);
                    ks.remotes().stream().map(r -> r.uri().toString()).forEach(names::add);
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
        var ks = registry.getDataset(conn.id(), dataset);
        if (ks.isEmpty()) return "no such dataset: " + dataset;
        if (isUrl(file)) {
            return ks.get().remote(file)
                    .map(r -> r.document().render())
                    .orElse("no such file: " + file);
        }
        ks.get().sync();
        return store.load(resolveFile(file)).document().render();
    }

    private static final long QUERY_TIMEOUT_MS = 10_000;
    private static final int RESULT_CAP = 1_000;

    @Tool(description = "Run a SPARQL query or UPDATE against a dataset. SELECT/ASK/CONSTRUCT/DESCRIBE are read-only; UPDATEs are replayed through the formatting-preserving tree mutations (removals from the file holding the triple, additions to the file holding the subject, else the first file)")
    public String sparql(McpConnection conn,
                         @ToolArg(description = "dataset name") String dataset,
                         @ToolArg(description = "SPARQL query or update") String query) {
        var ks = registry.getDataset(conn.id(), dataset);
        if (ks.isEmpty()) return "no such dataset: " + dataset;
        try {
            UpdateFactory.create(query);
            try {
                var outcome = ks.get().applyUpdate(query);
                return "ok: +" + outcome.added() + " / -" + outcome.removed() + " triples";
            } catch (dev.kg.store.FileConflictException e) {
                return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
            } catch (Exception e) {
                return "update error: " + e.getMessage();
            }
        } catch (QueryParseException notAnUpdate) {
            // not an update — fall through to query parsing
        }
        Query q;
        try {
            q = QueryFactory.create(query);
        } catch (QueryParseException e) {
            return "query error: " + e.getMessage();
        }
        try (QueryExecution qe = QueryExecutionFactory.create(q, ks.get().toDataset())) {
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

    @Tool(description = "Add a triple to a file of a dataset")
    public String addTriple(McpConnection conn,
                            @ToolArg(description = "dataset name") String dataset,
                            @ToolArg(description = "file in the dataset") String file,
                            @ToolArg(description = "subject term, e.g. ex:s or <https://...>") String subject,
                            @ToolArg(description = "predicate term") String predicate,
                            @ToolArg(description = "object term") String object) {
        var ks = registry.getDataset(conn.id(), dataset);
        if (ks.isEmpty()) return "no such dataset: " + dataset;
        var ro = readOnlyIfUrl(file);
        if (ro != null) return ro;
        try {
            ks.get().addTriple(resolveFile(file), subject, predicate, object);
            return "ok";
        } catch (dev.kg.store.FileConflictException e) {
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
        var ks = registry.getDataset(conn.id(), dataset);
        if (ks.isEmpty()) return "no such dataset: " + dataset;
        var ro = readOnlyIfUrl(file);
        if (ro != null) return ro;
        try {
            var removed = ks.get().removeTriple(resolveFile(file), subject, predicate, object);
            return removed ? "ok" : "not found";
        } catch (dev.kg.store.FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Canonicalize a Turtle file of a dataset: sort statement blocks and predicate-objects, normalize whitespace, keep comments")
    public String formatGraph(McpConnection conn,
                              @ToolArg(description = "dataset name") String dataset,
                              @ToolArg(description = "file in the dataset") String file,
                              @ToolArg(description = "predicate terms in priority order; 'a' is always first, the rest follow alphabetically", required = false) List<String> predicateOrder) {
        var ks = registry.getDataset(conn.id(), dataset);
        if (ks.isEmpty()) return "no such dataset: " + dataset;
        var ro = readOnlyIfUrl(file);
        if (ro != null) return ro;
        try {
            ks.get().formatFile(resolveFile(file), predicateOrder == null ? List.of() : predicateOrder);
            return "ok";
        } catch (dev.kg.store.FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Append a comment line at the end of a Turtle file of a dataset")
    public String addComment(McpConnection conn,
                             @ToolArg(description = "dataset name") String dataset,
                             @ToolArg(description = "file in the dataset") String file,
                             @ToolArg(description = "comment text (without #)") String comment) {
        var ks = registry.getDataset(conn.id(), dataset);
        if (ks.isEmpty()) return "no such dataset: " + dataset;
        var ro = readOnlyIfUrl(file);
        if (ro != null) return ro;
        try {
            ks.get().addComment(resolveFile(file), comment);
            return "ok";
        } catch (dev.kg.store.FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Validate a Turtle file of a dataset: parses it and reports statement/prefix counts, or the parse error")
    public String validateGraph(McpConnection conn,
                                @ToolArg(description = "dataset name") String dataset,
                                @ToolArg(description = "file in the dataset") String file) {
        var ks = registry.getDataset(conn.id(), dataset);
        if (ks.isEmpty()) return "no such dataset: " + dataset;
        try {
            if (isUrl(file)) {
                var doc = ks.get().remote(file)
                        .map(RemoteFile::document)
                        .orElseThrow(() -> new dev.kg.turtle.TurtleParseException("no such file: " + file));
                return "valid: " + doc.statements().size() + " statement(s), " + doc.directives().size() + " directive(s)";
            }
            ks.get().sync();
            var doc = store.load(resolveFile(file)).document();
            return "valid: " + doc.statements().size() + " statement(s), " + doc.directives().size() + " directive(s)";
        } catch (dev.kg.turtle.TurtleParseException e) {
            return "invalid: " + e.getMessage();
        }
    }
}
