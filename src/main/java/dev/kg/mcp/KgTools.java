package dev.kg.mcp;

import dev.kg.store.FileConflictException;
import dev.kg.manifest.KgManifest;
import dev.kg.manifest.KgManifestCodec;
import dev.kg.manifest.KgManifestException;
import dev.kg.store.GraphFileStore;
import dev.kg.store.RemoteFetchException;
import dev.kg.store.RemoteFile;
import dev.kg.store.UrlGraphLoader;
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
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

import static java.nio.file.Files.exists;
import static java.nio.file.Files.readString;
import static java.nio.file.Files.writeString;

/**
 * The MCP tool surface. Every tool takes the caller's {@link McpConnection} first and
 * resolves kgs only within that session's registry entry — foreign kgs are invisible.
 */
@ApplicationScoped
public class KgTools {

    private final GraphFileStore store;
    private final KgRegistry registry;
    private final ChangeSink changeSink;
    private final ResourceRegistrar resourceRegistrar;

    @Inject
    public KgTools(GraphFileStore store, KgRegistry registry, ChangeSink changeSink,
                   ResourceRegistrar resourceRegistrar) {
        this.store = store;
        this.registry = registry;
        this.changeSink = changeSink;
        this.resourceRegistrar = resourceRegistrar;
    }

    /** Test-friendly constructor without change push or resource registration. */
    @SuppressWarnings("unused")
    public KgTools(GraphFileStore store, KgRegistry registry) {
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

    @Tool(description = "List the knowledge graphs (kgs) loaded by this session")
    public String listKgs(McpConnection conn) {
        return guard("listKgs", () -> listKgs$impl(conn));
    }

    private String listKgs$impl(McpConnection conn) {
        return String.join("\n", registry.listKgs(conn.id()));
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
        return resolveFile(file, store.root());
    }

    /**
     * Resolves a file argument against the given base first, then as
     * given (absolute or working-directory-relative, e.g. {@code ../other/file.ttl}).
     * Falls back to the base-relative path when neither exists, so error messages
     * name the file as the caller wrote it.
     */
    private Path resolveFile(String file, Path base) {
        var inBase = base.resolve(file).toAbsolutePath().normalize();
        if (exists(inBase)) return inBase;
        var asGiven = Path.of(file).toAbsolutePath().normalize();
        if (exists(asGiven)) return asGiven;
        return inBase;
    }

    /** Remote files are read-only; returns the rejection message for a URL, null otherwise. */
    private static String readOnlyIfUrl(String file) {
        return isUrl(file) ? "read-only: cannot modify remote file " + file : null;
    }

    @Tool(description = "Create (load) a new kg from graph files (paths relative to the data root, or http(s) URLs for read-only remote files; remote owl:imports are fetched recursively)")
    public String loadKg(McpConnection conn,
                            @ToolArg(description = "name of the kg") String name,
                            @ToolArg(description = "graph files in the kg: paths relative to the data root (absolute or ../-style paths also work) or http(s) URLs (owl:imports are followed recursively)") List<String> files,
                            @ToolArg(description = "max remote files fetched per URL including transitive owl:imports; default 100", required = false) Integer maxRemoteFiles,
                            @ToolArg(description = "max size in bytes of a single fetched remote file; default 10485760 (10 MB)", required = false) Long maxRemoteFileBytes) {
        return guard("loadKg", () -> loadKg$impl(conn, name, files, maxRemoteFiles, maxRemoteFileBytes));
    }

    /** Convenience overload with default remote limits (not an MCP tool). */
    public String loadKg(McpConnection conn, String name, List<String> files) {
        return loadKg(conn, name, files, null, null);
    }

    private String loadKg$impl(McpConnection conn, String name, List<String> files, Integer maxRemoteFiles, Long maxRemoteFileBytes) {
        return loadKg$impl(conn, name, files, store.root(), maxRemoteFiles, maxRemoteFileBytes);
    }

    private String loadKg$impl(McpConnection conn, String name, List<String> files, Path base) {
        return loadKg$impl(conn, name, files, base, null, null);
    }

    private String loadKg$impl(McpConnection conn, String name, List<String> files, Path base, Integer maxRemoteFiles, Long maxRemoteFileBytes) {
        var maxFiles = maxRemoteFiles != null ? maxRemoteFiles : UrlGraphLoader.DEFAULT_MAX_FILES;
        var maxBytes = maxRemoteFileBytes != null ? maxRemoteFileBytes : UrlGraphLoader.DEFAULT_MAX_FILE_BYTES;
        var paths = new ArrayList<Path>();
        for (var file : files) {
            if (isUrl(file)) continue;
            var path = resolveFile(file, base);
            if (!exists(path)) return "no such file: " + file;
            paths.add(path);
        }
        var kg = registry.createKg(conn.id(), name, store, paths);
        for (var url : files) {
            if (!isUrl(url)) continue;
            try {
                kg.addRemote(url, maxFiles, maxBytes);
            } catch (RemoteFetchException e) {
                registry.unloadKg(conn.id(), name);
                return "error: " + e.getMessage();
            }
        }
        kg.setChangeListener(changeSink::fileChanged);
        resourceRegistrar.register(conn, kg);
        try {
            kg.sync();
        } catch (TurtleParseException e) {
            registry.unloadKg(conn.id(), name);
            return "invalid turtle in kg '" + name + "': " + e.getMessage();
        }
        return "loaded kg '" + name + "' with " + files.size() + " file(s)";
    }

    @Tool(description = "Unload a kg from this session (files on disk are untouched)")
    public String unloadKg(McpConnection conn,
                               @ToolArg(description = "kg name") String kg) {
        return guard("unloadKg", () -> unloadKg$impl(conn, kg));
    }

    private String unloadKg$impl(McpConnection conn, String kg) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        for (var file : graph.get().files()) resourceRegistrar.unregisterFile(graph.get(), file);
        registry.unloadKg(conn.id(), kg);
        resourceRegistrar.notifyListChanged(conn);
        return "unloaded kg '" + kg + "'";
    }

    public static final String DEFAULT_MANIFEST = "knowledge-graph.yaml";

    /** The default manifest location: {@code knowledge-graph.yaml} in the server process's working directory. */
    public static Path defaultManifestPath() {
        return Path.of(DEFAULT_MANIFEST).toAbsolutePath().normalize();
    }

    /** Manifests default to the working directory; explicit paths resolve like graph files. */
    private Path resolveManifest(String file) {
        return file == null ? defaultManifestPath() : resolveFile(file);
    }

    /** A validated manifest argument: display name as given, resolved path, or an error message. */
    private record ManifestTarget(String displayName, Path path, String error) {
    }

    private ManifestTarget manifestTarget(String file) {
        var displayName = file == null ? DEFAULT_MANIFEST : file;
        if (displayName.endsWith(".ttl")) {
            return new ManifestTarget(displayName, null, "error: the manifest must not be a .ttl file: " + displayName);
        }
        return new ManifestTarget(displayName, resolveManifest(file), null);
    }

    @Tool(description = "Load all knowledge graphs from a manifest file (default: knowledge-graph.yaml in the working directory): each entry under 'knowledge-graphs' becomes a loaded kg. A kg that is already loaded is an error for that entry (unloadKg first to reload); other entries still load")
    public String loadManifest(McpConnection conn,
                               @ToolArg(description = "manifest file: path relative to the data root (absolute or ../-style paths also work); defaults to knowledge-graph.yaml in the working directory", required = false) String file) {
        return guard("loadManifest", () -> loadManifest$impl(conn, file));
    }

    private String loadManifest$impl(McpConnection conn, String file) {
        var target = manifestTarget(file);
        if (target.error() != null) return target.error();
        var manifestFile = target.displayName();
        var path = target.path();
        if (!exists(path)) return "no such manifest: " + manifestFile;
        KgManifest manifest;
        try {
            manifest = KgManifestCodec.parse(readString(path));
        } catch (KgManifestException e) {
            return "invalid manifest " + manifestFile + ": " + e.getMessage();
        } catch (java.io.IOException e) {
            return "error: cannot read manifest " + manifestFile + ": " + e.getMessage();
        }
        // manifest entries are relative to the manifest file's own directory (URLs pass through)
        var manifestDir = path.toAbsolutePath().normalize().getParent();
        var lines = new ArrayList<String>();
        for (var entry : manifest.knowledgeGraphs().entrySet()) {
            lines.add(loadManifestEntry(conn, manifestDir, entry));
        }
        return lines.isEmpty() ? "manifest " + manifestFile + " contains no knowledge graphs" : String.join("\n", lines);
    }

    private String loadManifestEntry(McpConnection conn, Path manifestDir, Map.Entry<String, KgManifest.KgEntry> entry) {
        var kgName = entry.getKey();
        if (registry.getKg(conn.id(), kgName).isPresent()) {
            return "error: kg '" + kgName + "' is already loaded (unloadKg '" + kgName + "' first to reload from the manifest)";
        }
        return loadKg$impl(conn, kgName, entry.getValue().files(), manifestDir);
    }

    @Tool(description = "Save this session's loaded knowledge graphs to a manifest file (default: knowledge-graph.yaml in the working directory) in the exact format loadManifest reads")
    public String saveManifest(McpConnection conn,
                               @ToolArg(description = "manifest file: path relative to the data root (absolute or ../-style paths also work); defaults to knowledge-graph.yaml in the working directory", required = false) String file) {
        return guard("saveManifest", () -> saveManifest$impl(conn, file));
    }

    private String saveManifest$impl(McpConnection conn, String file) {
        var target = manifestTarget(file);
        if (target.error() != null) return target.error();
        var manifestFile = target.displayName();
        var path = target.path();
        var manifestDir = path.toAbsolutePath().normalize().getParent();
        var graphs = new TreeMap<String, KgManifest.KgEntry>();
        for (var kgName : registry.listKgs(conn.id())) {
            var kg = registry.getKg(conn.id(), kgName).orElseThrow();
            var files = new ArrayList<String>();
            // saved paths are relative to the manifest's own directory, so loadManifest resolves them back
            for (var f : kg.files()) files.add(manifestDir.relativize(f.toAbsolutePath().normalize()).toString());
            for (var r : kg.remotes()) files.add(r.uri().toString());
            graphs.put(kgName, new KgManifest.KgEntry(files));
        }
        try {
            writeString(path, KgManifestCodec.render(new KgManifest(graphs)));
        } catch (java.io.IOException e) {
            return "error: " + e.getMessage();
        }
        return "saved manifest " + manifestFile + " with " + graphs.size() + " kg(s)";
    }

    @Tool(description = "Load an existing data-root file or a remote http(s) URL (read-only) into a kg")
    public String loadFile(McpConnection conn,
                           @ToolArg(description = "kg name") String kg,
                           @ToolArg(description = "file path relative to the data root, or http(s) URL of a remote Turtle file") String file,
                           @ToolArg(description = "max remote files fetched for the URL including transitive owl:imports; default 100", required = false) Integer maxRemoteFiles,
                           @ToolArg(description = "max size in bytes of a single fetched remote file; default 10485760 (10 MB)", required = false) Long maxRemoteFileBytes) {
        return guard("loadFile", () -> loadFile$impl(conn, kg, file, maxRemoteFiles, maxRemoteFileBytes));
    }

    /** Convenience overload with default remote limits (not an MCP tool). */
    public String loadFile(McpConnection conn, String kg, String file) {
        return loadFile(conn, kg, file, null, null);
    }

    private String loadFile$impl(McpConnection conn, String kg, String file, Integer maxRemoteFiles, Long maxRemoteFileBytes) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        if (isUrl(file)) {
            var maxFiles = maxRemoteFiles != null ? maxRemoteFiles : UrlGraphLoader.DEFAULT_MAX_FILES;
            var maxBytes = maxRemoteFileBytes != null ? maxRemoteFileBytes : UrlGraphLoader.DEFAULT_MAX_FILE_BYTES;
            try {
                graph.get().addRemote(file, maxFiles, maxBytes);
            } catch (RemoteFetchException e) {
                return "error: " + e.getMessage();
            }
            resourceRegistrar.notifyListChanged(conn);
            return "ok";
        }
        var path = resolveFile(file);
        if (!exists(path)) return "no such file: " + file;
        graph.get().loadFile(path);
        resourceRegistrar.registerFile(conn, graph.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "Unload a file from a kg (the file stays on disk; a remote URL is simply forgotten)")
    public String unloadFile(McpConnection conn,
                             @ToolArg(description = "kg name") String kg,
                             @ToolArg(description = "file path relative to the data root, or http(s) URL of a remote file") String file) {
        return guard("unloadFile", () -> unloadFile$impl(conn, kg, file));
    }

    private String unloadFile$impl(McpConnection conn, String kg, String file) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        if (isUrl(file)) {
            if (graph.get().remote(file).isEmpty()) return "no such file: " + file;
            graph.get().unloadRemote(file);
            resourceRegistrar.notifyListChanged(conn);
            return "ok";
        }
        var path = resolveFile(file);
        graph.get().unloadFile(path);
        resourceRegistrar.unregisterFile(graph.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "Create a new empty Turtle file in the data root and load it into a kg")
    public String createFile(McpConnection conn,
                             @ToolArg(description = "kg name") String kg,
                             @ToolArg(description = "file path relative to the data root") String file) {
        return guard("createFile", () -> createFile$impl(conn, kg, file));
    }

    private String createFile$impl(McpConnection conn, String kg, String file) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        var path = resolveFile(file);
        if (exists(path)) return "already exists: " + file;
        try {
            writeString(path, "");
            store.clearDeletedMarker(path);
        } catch (java.io.IOException e) {
            return "error: " + e.getMessage();
        }
        graph.get().loadFile(path);
        resourceRegistrar.registerFile(conn, graph.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "Delete a file from disk (writes a tombstone marker) and unload it from the kg")
    public String removeFile(McpConnection conn,
                             @ToolArg(description = "kg name") String kg,
                             @ToolArg(description = "file path relative to the data root") String file) {
        return guard("removeFile", () -> removeFile$impl(conn, kg, file));
    }

    private String removeFile$impl(McpConnection conn, String kg, String file) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        var path = resolveFile(file);
        try {
            graph.get().removeFile(path, conn.id());
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
        resourceRegistrar.unregisterFile(graph.get(), path);
        resourceRegistrar.notifyListChanged(conn);
        return "ok";
    }

    @Tool(description = "List the files of a kg")
    public String listFiles(McpConnection conn, @ToolArg(description = "kg name") String kg) {
        return guard("listFiles", () -> listFiles$impl(conn, kg));
    }

    private String listFiles$impl(McpConnection conn, String kg) {
        return registry.getKg(conn.id(), kg)
                .map(graph -> {
                    var names = new ArrayList<String>();
                    graph.files().stream()
                            .map(p -> store.root().toAbsolutePath().normalize().relativize(p).toString())
                            .forEach(names::add);
                    graph.remotes().stream().map(r -> r.uri().toString()).forEach(names::add);
                    return names.stream().sorted()
                            .reduce((a, b) -> a + "\n" + b)
                            .orElse("(empty)");
                })
                .orElse("no such kg: " + kg);
    }

    @Tool(description = "Read a raw Turtle file of a kg (local path relative to the data root, or http(s) URL of a remote file)")
    public String readFile(McpConnection conn,
                           @ToolArg(description = "kg name") String kg,
                           @ToolArg(description = "file in the kg: relative path or http(s) URL") String file) {
        return guard("readFile", () -> readFile$impl(conn, kg, file));
    }

    private String readFile$impl(McpConnection conn, String kg, String file) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        if (isUrl(file)) {
            return graph.get().remote(file)
                    .map(r -> r.document().render())
                    .orElse("no such file: " + file);
        }
        graph.get().sync();
        return store.load(resolveFile(file)).document().render();
    }

    private static final long QUERY_TIMEOUT_MS = 10_000;
    private static final int RESULT_CAP = 1_000;

    @Tool(description = "Run a SPARQL query or UPDATE against a kg. SELECT/ASK/CONSTRUCT/DESCRIBE are read-only; UPDATEs are replayed through the formatting-preserving tree mutations (removals from the file holding the triple, additions to the file holding the subject, else the first file)")
    public String sparql(McpConnection conn,
                         @ToolArg(description = "kg name") String kg,
                         @ToolArg(description = "SPARQL query or update") String query) {
        return guard("sparql", () -> sparql$impl(conn, kg, query));
    }

    private String sparql$impl(McpConnection conn, String kg, String query) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        try {
            UpdateFactory.create(query);
            try {
                var outcome = graph.get().applyUpdate(query);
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
        try (QueryExecution execution = QueryExecutionFactory.create(parsedQuery, graph.get().toDataset())) {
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

    @Tool(description = "Add a triple to a file of a kg")
    public String addTriple(McpConnection conn,
                            @ToolArg(description = "kg name") String kg,
                            @ToolArg(description = "file in the kg") String file,
                            @ToolArg(description = "subject term, e.g. ex:s or <https://...>") String subject,
                            @ToolArg(description = "predicate term") String predicate,
                            @ToolArg(description = "object term") String object) {
        return guard("addTriple", () -> addTriple$impl(conn, kg, file, subject, predicate, object));
    }

    private String addTriple$impl(McpConnection conn, String kg, String file, String subject, String predicate, String object) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        try {
            graph.get().addTriple(resolveFile(file), subject, predicate, object);
            return "ok";
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Remove a triple from a file of a kg")
    public String removeTriple(McpConnection conn,
                               @ToolArg(description = "kg name") String kg,
                               @ToolArg(description = "file in the kg") String file,
                               @ToolArg(description = "subject term") String subject,
                               @ToolArg(description = "predicate term") String predicate,
                               @ToolArg(description = "object term") String object) {
        return guard("removeTriple", () -> removeTriple$impl(conn, kg, file, subject, predicate, object));
    }

    private String removeTriple$impl(McpConnection conn, String kg, String file, String subject, String predicate, String object) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        try {
            var removed = graph.get().removeTriple(resolveFile(file), subject, predicate, object);
            return removed ? "ok" : "not found";
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Canonicalize a Turtle file of a kg: sort statement blocks and predicate-objects, normalize whitespace, keep comments")
    public String formatGraph(McpConnection conn,
                              @ToolArg(description = "kg name") String kg,
                              @ToolArg(description = "file in the kg") String file,
                              @ToolArg(description = "predicate terms in priority order; 'a' is always first, the rest follow alphabetically", required = false) List<String> predicateOrder) {
        return guard("formatGraph", () -> formatGraph$impl(conn, kg, file, predicateOrder));
    }

    private String formatGraph$impl(McpConnection conn, String kg, String file, List<String> predicateOrder) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        try {
            graph.get().formatFile(resolveFile(file), predicateOrder == null ? List.of() : predicateOrder);
            return "ok";
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Append a comment line at the end of a Turtle file of a kg")
    public String addComment(McpConnection conn,
                             @ToolArg(description = "kg name") String kg,
                             @ToolArg(description = "file in the kg") String file,
                             @ToolArg(description = "comment text (without #)") String comment) {
        return guard("addComment", () -> addComment$impl(conn, kg, file, comment));
    }

    private String addComment$impl(McpConnection conn, String kg, String file, String comment) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        var readOnly = readOnlyIfUrl(file);
        if (readOnly != null) return readOnly;
        try {
            graph.get().addComment(resolveFile(file), comment);
            return "ok";
        } catch (FileConflictException e) {
            return "CONFLICT: " + e.getMessage() + " — re-read the file and retry";
        }
    }

    @Tool(description = "Validate a Turtle file of a kg: parses it and reports statement/prefix counts, or the parse error")
    public String validateGraph(McpConnection conn,
                                @ToolArg(description = "kg name") String kg,
                                @ToolArg(description = "file in the kg") String file) {
        return guard("validateGraph", () -> validateGraph$impl(conn, kg, file));
    }

    private String validateGraph$impl(McpConnection conn, String kg, String file) {
        var graph = registry.getKg(conn.id(), kg);
        if (graph.isEmpty()) return "no such kg: " + kg;
        try {
            if (isUrl(file)) {
                var doc = graph.get().remote(file)
                        .map(RemoteFile::document)
                        .orElseThrow(() -> new TurtleParseException("no such file: " + file));
                return "valid: " + doc.statements().size() + " statement(s), " + doc.directives().size() + " directive(s)";
            }
            graph.get().sync();
            var doc = store.load(resolveFile(file)).document();
            return "valid: " + doc.statements().size() + " statement(s), " + doc.directives().size() + " directive(s)";
        } catch (TurtleParseException e) {
            return "invalid: " + e.getMessage();
        }
    }
}
