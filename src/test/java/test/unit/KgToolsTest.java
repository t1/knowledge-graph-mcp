package test.unit;

import dev.kg.mcp.KgTools;
import dev.kg.mcp.KgRegistry;
import dev.kg.store.GraphFileStore;
import io.quarkiverse.mcp.server.InitialRequest;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.McpLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.BDDAssertions.then;

class KgToolsTest {

    @TempDir Path dir;

    private record FakeConnection(String id) implements McpConnection {
        @Override public Status status() { return Status.IN_OPERATION; }
        @Override public InitialRequest initialRequest() { return null; }
        @Override public McpLog.LogLevel logLevel() { return McpLog.LogLevel.INFO; }
        @Override public String serverName() { return "test"; }
        @Override public boolean isTransient() { return false; }
    }

    private KgTools tools() {
        return new KgTools(new GraphFileStore(dir), new KgRegistry());
    }

    private Path writeGraph() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);
        return file;
    }

    @Test void shouldLoadDatasetIncludingUrl() throws Exception {
        writeGraph();
        try (var server = FakeTtlServer.serving("/remote.ttl", """
                @prefix ex: <https://ex/> .
                ex:r ex:p ex:o .
                """)) {
            var url = server.url("/remote.ttl");
            var tools = tools();

            var created = tools.loadKg(new FakeConnection("s1"), "work", List.of("a.ttl", url));

            then(created).contains("work").contains("2 file(s)");
        }
    }

    @Test void shouldLoadUrlIntoExistingDatasetViaLoadFile() throws Exception {
        writeGraph();
        try (var server = FakeTtlServer.serving("/remote.ttl", """
                @prefix ex: <https://ex/> .
                ex:r ex:p ex:o .
                """)) {
            var url = server.url("/remote.ttl");
            var tools = tools();
            var conn = new FakeConnection("s1");
            tools.loadKg(conn, "work", List.of("a.ttl"));

            var result = tools.loadFile(conn, "work", url);

            then(result).isEqualTo("ok");
            then(tools.listFiles(conn, "work")).contains(url);
        }
    }

    @Test void shouldReadUrlContentViaReadFile() throws Exception {
        writeGraph();
        try (var server = FakeTtlServer.serving("/remote.ttl", """
                @prefix ex: <https://ex/> .
                # remote comment
                ex:r ex:p ex:o .
                """)) {
            var url = server.url("/remote.ttl");
            var tools = tools();
            var conn = new FakeConnection("s1");
            tools.loadKg(conn, "work", List.of("a.ttl", url));

            var content = tools.readFile(conn, "work", url);

            then(content).contains("# remote comment").contains("ex:r ex:p ex:o");
        }
    }

    @Test void shouldRunSparqlOverUrlContent() throws Exception {
        writeGraph();
        try (var server = FakeTtlServer.serving("/remote.ttl", """
                @prefix ex: <https://ex/> .
                ex:r ex:p ex:remote .
                """)) {
            var url = server.url("/remote.ttl");
            var tools = tools();
            var conn = new FakeConnection("s1");
            tools.loadKg(conn, "work", List.of("a.ttl", url));

            var select = tools.sparql(conn, "work", "PREFIX ex: <https://ex/> SELECT ?o WHERE { ex:r ex:p ?o }");

            then(select).contains("https://ex/remote");
        }
    }

    @Test void shouldRejectMutationsOnUrlFile() throws Exception {
        writeGraph();
        try (var server = FakeTtlServer.serving("/remote.ttl", """
                @prefix ex: <https://ex/> .
                ex:r ex:p ex:o .
                """)) {
            var url = server.url("/remote.ttl");
            var tools = tools();
            var conn = new FakeConnection("s1");
            tools.loadKg(conn, "work", List.of("a.ttl", url));

            then(tools.addTriple(conn, "work", url, "ex:r", "ex:q", "ex:u")).contains("read-only");
            then(tools.removeTriple(conn, "work", url, "ex:r", "ex:p", "ex:o")).contains("read-only");
            then(tools.formatGraph(conn, "work", url, null)).contains("read-only");
            then(tools.addComment(conn, "work", url, "note")).contains("read-only");
            then(tools.removeFile(conn, "work", url)).contains("read-only");
            then(tools.readFile(conn, "work", url)).contains("ex:r ex:p ex:o"); // unchanged
        }
    }

    @Test void shouldReportErrorWhenUrlIsNotFetchable() throws Exception {
        writeGraph();
        try (var server = FakeTtlServer.notFound("/missing.ttl")) {
            var url = server.url("/missing.ttl");
            var tools = tools();
            var conn = new FakeConnection("s1");
            tools.loadKg(conn, "work", List.of("a.ttl"));

            var viaLoadFile = tools.loadFile(conn, "work", url);
            var viaLoadDataset = tools.loadKg(conn, "broken", List.of(url));

            then(viaLoadFile).startsWith("error:").contains("404");
            then(viaLoadDataset).startsWith("error:").contains("404");
            then(tools.listKgs(conn)).contains("work").doesNotContain("broken");
        }
    }

    @Test void shouldUnloadAndValidateUrlFile() throws Exception {
        writeGraph();
        try (var server = FakeTtlServer.serving("/remote.ttl", """
                @prefix ex: <https://ex/> .
                ex:r ex:p ex:o .
                """)) {
            var url = server.url("/remote.ttl");
            var tools = tools();
            var conn = new FakeConnection("s1");
            tools.loadKg(conn, "work", List.of("a.ttl", url));

            then(tools.validateGraph(conn, "work", url)).contains("valid: 1 statement(s)");
            then(tools.unloadFile(conn, "work", url)).isEqualTo("ok");
            then(tools.listFiles(conn, "work")).doesNotContain(url).contains("a.ttl");
            then(tools.readFile(conn, "work", url)).contains("no such file");
        }
    }

    @Test void shouldCreateSetAndListFiles() throws Exception {
        writeGraph();
        var tools = tools();

        var created = tools.loadKg(new FakeConnection("s1"), "work", List.of("a.ttl"));
        var sets = tools.listKgs(new FakeConnection("s1"));
        var files = tools.listFiles(new FakeConnection("s1"), "work");

        then(created).contains("work");
        then(sets).contains("work");
        then(files).contains("a.ttl");
    }

    @Test void shouldAddTripleViaTool() throws Exception {
        var file = writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.addTriple(conn, "work", "a.ttl", "ex:s", "ex:q", "ex:u");

        then(result).contains("ok");
        then(Files.readString(file)).contains("ex:q ex:u");
    }

    @Test void shouldRunReadOnlySparql() throws Exception {
        writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var select = tools.sparql(conn, "work", "PREFIX ex: <https://ex/> SELECT ?o WHERE { ex:s ex:p ?o }");

        then(select).contains("https://ex/o");
    }

    @Test void shouldApplyInsertUpdatePreservingComments() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                # a comment about s
                ex:s ex:p ex:o .
                """);
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.sparql(conn, "work",
                "PREFIX ex: <https://ex/> INSERT DATA { ex:s ex:q ex:u }");

        then(result).contains("+1 / -0");
        var content = Files.readString(file);
        then(content).contains("# a comment about s");
        then(content).contains("ex:q ex:u");
    }

    @Test void shouldApplyDeleteUpdate() throws Exception {
        var file = writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.sparql(conn, "work",
                "PREFIX ex: <https://ex/> DELETE WHERE { ex:s ex:p ?o }");

        then(result).contains("+0 / -1");
        then(Files.readString(file)).doesNotContain("ex:p ex:o");
    }

    @Test void shouldApplyUpdateWithLiteralAndPrefixCompression() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.sparql(conn, "work",
                "PREFIX ex: <https://ex/> INSERT DATA { ex:s ex:name \"hello world\" }");

        then(result).contains("+1 / -0");
        var content = Files.readString(file);
        then(content).contains("ex:name \"hello world\"");
        then(content).contains("@prefix ex:"); // prefix reused, not <https://ex/...>
    }

    @Test void shouldReturnConflictOnUpdateAfterExternalChange() throws Exception {
        var file = writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));
        tools.readFile(conn, "work", "a.ttl"); // sync
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:other .
                """);

        var result = tools.sparql(conn, "work",
                "PREFIX ex: <https://ex/> INSERT DATA { ex:s ex:q ex:u }");

        then(result).contains("CONFLICT");
    }

    @Test void shouldReturnConflictOnExternalChange() throws Exception {
        var file = writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));
        var read = tools.readFile(conn, "work", "a.ttl"); // sync
        then(read).contains("ex:p");
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:other .
                """);

        var result = tools.addTriple(conn, "work", "a.ttl", "ex:s", "ex:q", "ex:u");

        then(result).contains("CONFLICT");
    }

    @Test void shouldRejectForeignSet() throws Exception {
        writeGraph();
        var tools = tools();
        tools.loadKg(new FakeConnection("s1"), "work", List.of("a.ttl"));

        var result = tools.listFiles(new FakeConnection("s2"), "work");

        then(result).contains("no such kg");
    }

    @Test void shouldFormatGraphViaTool() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:b ex:p ex:o .
                ex:a ex:q ex:u .
                """);
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.formatGraph(conn, "work", "a.ttl", null);

        then(result).contains("ok");
        var content = Files.readString(file);
        then(content).contains("@prefix ex:");
        then(content.indexOf("ex:a ex:q ex:u")).isLessThan(content.indexOf("ex:b ex:p ex:o"));
    }

    @Test void shouldFormatGraphWithPredicateOrderViaTool() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o ; a ex:Class ; ex:name "n" .
                """);
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.formatGraph(conn, "work", "a.ttl", List.of("ex:name"));

        then(result).contains("ok");
        var content = Files.readString(file);
        then(content.indexOf("a ex:Class")).isLessThan(content.indexOf("ex:name"))
                .isLessThan(content.indexOf("ex:p ex:o"));
    }

    @Test void shouldAddCommentViaTool() throws Exception {
        var file = writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.addComment(conn, "work", "a.ttl", "a note");

        then(result).contains("ok");
        then(Files.readString(file)).endsWith("# a note\n");
    }

    @Test void shouldRemoveTripleViaTool() throws Exception {
        var file = writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));
        tools.addTriple(conn, "work", "a.ttl", "ex:s", "ex:q", "ex:u");

        var removed = tools.removeTriple(conn, "work", "a.ttl", "ex:s", "ex:q", "ex:u");
        var again = tools.removeTriple(conn, "work", "a.ttl", "ex:s", "ex:q", "ex:u");

        then(removed).contains("ok");
        then(Files.readString(file)).doesNotContain("ex:q");
        then(again).contains("not found");
    }

    @Test void shouldValidateGraphViaTool() throws Exception {
        var file = writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var valid = tools.validateGraph(conn, "work", "a.ttl");
        Files.writeString(file, "ex:s ex:p .\n");
        var invalid = tools.validateGraph(conn, "work", "a.ttl");

        then(valid).contains("valid");
        then(invalid).contains("invalid");
    }

    @Test void shouldLoadDatasetWithPathOutsideDataRoot() throws Exception {
        var outside = dir.getParent().resolve("outside-" + UUID.randomUUID() + ".ttl");
        Files.writeString(outside, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);
        try {
            var tools = tools();
            var conn = new FakeConnection("s1");

            var viaAbsolute = tools.loadKg(conn, "abs", List.of(outside.toString()));
            var viaDotDot = tools.loadKg(conn, "rel", List.of("../" + outside.getFileName()));

            then(viaAbsolute).contains("loaded kg 'abs'").contains("1 file(s)");
            then(viaDotDot).contains("loaded kg 'rel'").contains("1 file(s)");
            then(tools.sparql(conn, "abs", "PREFIX ex: <https://ex/> SELECT ?o WHERE { ex:s ex:p ?o }"))
                    .contains("https://ex/o");
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test void shouldReportMissingFileOnLoadDatasetInsteadOfThrowing() {
        var tools = tools();
        var conn = new FakeConnection("s1");

        var result = tools.loadKg(conn, "bad", List.of("data/shop/sales.ttl"));

        then(result).startsWith("no such file:").contains("data/shop/sales.ttl");
        then(tools.listKgs(conn)).isEmpty();
    }

    @Test void shouldQueryMultiFileDatasetWhenOneFileHasBooleanLiteral() throws Exception {
        Files.writeString(dir.resolve("sales.ttl"), """
                @prefix ddd: <https://ddd/> .
                ddd:Sales ddd:synchronous true .
                """);
        Files.writeString(dir.resolve("orders.ttl"), """
                @prefix ex: <https://ex/> .
                ex:Order ex:total 42 .
                """);
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "shop", List.of("sales.ttl", "orders.ttl"));

        var ask = tools.sparql(conn, "shop", "PREFIX ddd: <https://ddd/> ASK { ?s ddd:synchronous true }");
        var select = tools.sparql(conn, "shop", "SELECT ?s ?p ?o WHERE { ?s ?p ?o }");

        then(ask).isEqualTo("true");
        then(select).contains("https://ddd/Sales").contains("https://ddd/synchronous")
                .contains("https://ex/Order").contains("42");
    }

    @Test void shouldSurfaceParserErrorForUndeclaredPrefix() throws Exception {
        writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.sparql(conn, "work", "SELECT ?label WHERE { <https://ex/s> rdfs:label ?label }");

        then(result).startsWith("query error:").contains("rdfs");
    }

    @Test void shouldUnloadKgViaTool() throws Exception {
        var file = writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.unloadKg(conn, "work");
        var again = tools.unloadKg(conn, "work");

        then(result).contains("unloaded kg 'work'");
        then(tools.listKgs(conn)).isEmpty();
        then(again).contains("no such kg");
        then(Files.exists(file)).isTrue(); // file untouched
    }

    @Test void shouldLoadUnloadCreateRemoveFileViaTool() throws Exception {
        var file = writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        then(tools.unloadFile(conn, "work", "a.ttl")).isEqualTo("ok");
        then(tools.listFiles(conn, "work")).contains("(empty)");
        then(tools.loadFile(conn, "work", "a.ttl")).isEqualTo("ok");
        then(tools.listFiles(conn, "work")).contains("a.ttl");

        var created = dir.resolve("new.ttl");
        then(tools.createFile(conn, "work", "new.ttl")).isEqualTo("ok");
        then(Files.exists(created)).isTrue();
        then(tools.createFile(conn, "work", "new.ttl")).contains("already exists");

        then(tools.removeFile(conn, "work", "a.ttl")).isEqualTo("ok");
        then(Files.exists(file)).isFalse();
        then(Files.exists(dir.resolve("a.ttl.deleted"))).isTrue();

        Files.writeString(file, "ex:s ex:p ex:external .\n"); // stale relative to nothing: reload then conflict
        tools.loadFile(conn, "work", "a.ttl");
        tools.readFile(conn, "work", "a.ttl");
        Files.writeString(file, "ex:s ex:p ex:changed .\n");
        then(tools.removeFile(conn, "work", "a.ttl")).startsWith("CONFLICT");
    }

    @Test void shouldLoadAllKgsFromManifest() throws Exception {
        writeGraph();
        Files.writeString(dir.resolve("b.ttl"), "ex:t ex:p ex:o .\n");
        Files.writeString(dir.resolve("knowledge-graph.yaml"), """
                knowledge-graphs:
                  domain:
                    files: [a.ttl]
                  extras:
                    files: [b.ttl]
                """);
        var tools = tools();
        var conn = new FakeConnection("s1");

        var result = tools.loadManifest(conn, "knowledge-graph.yaml");

        then(result).contains("domain").contains("extras");
        then(tools.listKgs(conn)).contains("domain").contains("extras");
        then(tools.listFiles(conn, "domain")).contains("a.ttl");
        then(tools.listFiles(conn, "extras")).contains("b.ttl");
    }

    @Test void shouldReportPerKgManifestErrorsAndContinue() throws Exception {
        writeGraph();
        Files.writeString(dir.resolve("knowledge-graph.yaml"), """
                knowledge-graphs:
                  broken:
                    files: [missing.ttl]
                  fine:
                    files: [a.ttl]
                """);
        var tools = tools();
        var conn = new FakeConnection("s1");

        var result = tools.loadManifest(conn, "knowledge-graph.yaml");

        then(result).contains("no such file: missing.ttl");
        then(result).contains("fine");
        then(tools.listKgs(conn)).isEqualTo("fine");
    }

    @Test void shouldFailAlreadyLoadedKgButContinueWithOtherManifestEntries() throws Exception {
        writeGraph();
        Files.writeString(dir.resolve("knowledge-graph.yaml"), """
                knowledge-graphs:
                  work:
                    files: [a.ttl]
                  fresh:
                    files: [a.ttl]
                """);
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var result = tools.loadManifest(conn, "knowledge-graph.yaml");

        then(result).contains("error: kg 'work' is already loaded");
        then(result).contains("fresh");
        then(tools.listKgs(conn)).contains("work").contains("fresh");
    }

    @Test void shouldSaveManifestAndReloadItInAnotherSession() throws Exception {
        writeGraph();
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("a.ttl"));

        var saved = tools.saveManifest(conn, "knowledge-graph.yaml");

        then(saved).contains("knowledge-graph.yaml").contains("1 kg");
        var yaml = Files.readString(dir.resolve("knowledge-graph.yaml"));
        then(yaml).contains("knowledge-graphs:").contains("work:").contains("files:").contains("a.ttl");

        var otherTools = tools();
        var otherConn = new FakeConnection("s2");
        var loaded = otherTools.loadManifest(otherConn, "knowledge-graph.yaml");
        then(loaded).contains("work");
        then(otherTools.listFiles(otherConn, "work")).contains("a.ttl");
    }

    @Test void shouldResolveManifestFilesRelativeToTheManifestItself() throws Exception {
        var sub = Files.createDirectories(dir.resolve("sub"));
        Files.writeString(sub.resolve("a.ttl"), "ex:s ex:p ex:o .\n");
        Files.writeString(sub.resolve("knowledge-graph.yaml"), """
                knowledge-graphs:
                  nested:
                    files: [a.ttl]
                """);
        var tools = tools();
        var conn = new FakeConnection("s1");

        var result = tools.loadManifest(conn, "sub/knowledge-graph.yaml");

        then(result).contains("nested");
        then(tools.listFiles(conn, "nested")).contains("sub/a.ttl");
    }

    @Test void shouldSaveManifestPathsRelativeToTheManifestItself() throws Exception {
        var sub = Files.createDirectories(dir.resolve("sub"));
        Files.writeString(sub.resolve("a.ttl"), "ex:s ex:p ex:o .\n");
        var tools = tools();
        var conn = new FakeConnection("s1");
        tools.loadKg(conn, "work", List.of("sub/a.ttl"));

        var saved = tools.saveManifest(conn, "sub/knowledge-graph.yaml");

        then(saved).contains("1 kg");
        var yaml = Files.readString(sub.resolve("knowledge-graph.yaml"));
        then(yaml).contains("- a.ttl");
        then(yaml).doesNotContain("sub/a.ttl");
    }

    @Test void shouldRejectTtlManifestPath() throws Exception {
        var tools = tools();
        var conn = new FakeConnection("s1");

        then(tools.loadManifest(conn, "manifest.ttl")).contains(".ttl");
        then(tools.saveManifest(conn, "manifest.ttl")).contains(".ttl");
    }

    @Test void shouldReportMissingManifest() throws Exception {
        var tools = tools();

        then(tools.loadManifest(new FakeConnection("s1"), "absent.yaml")).contains("no such manifest");
    }

    @Test void shouldDefaultManifestToWorkingDirectory() {
        then(KgTools.defaultManifestPath())
                .isEqualTo(Path.of("knowledge-graph.yaml").toAbsolutePath().normalize());
    }
}
