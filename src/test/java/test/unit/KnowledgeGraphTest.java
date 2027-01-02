package test.unit;

import dev.kg.store.FileConflictException;
import dev.kg.store.GraphFileStore;
import dev.kg.store.KnowledgeGraph;
import dev.kg.store.RemoteFetchException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.BDDAssertions.then;
import static org.assertj.core.api.BDDAssertions.thenThrownBy;

class KnowledgeGraphTest {

    @TempDir Path dir;

    private Path writeGraph() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);
        return file;
    }

    @Test void shouldMutateWhenSynced() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeGraph("s1", store, file);
        set.sync();

        set.addTriple(file, "ex:s", "ex:q", "ex:u");

        then(Files.readString(file)).contains("ex:q ex:u");
    }

    @Test void shouldConflictWhenFileChangedExternally() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeGraph("s1", store, file);
        set.sync();
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:changed .
                """);

        thenThrownBy(() -> set.addTriple(file, "ex:s", "ex:q", "ex:u"))
                .isInstanceOf(FileConflictException.class);
    }

    @Test void shouldBuildJenaDatasetFromFiles() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeGraph("s1", store, file);
        set.sync();

        var kg = set.toDataset();

        then(kg.getDefaultModel().size()).isEqualTo(1);
    }

    @Test void shouldFormatFileWithPredicateOrder() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o ; a ex:Class .
                """);
        var store = new GraphFileStore(dir);
        var set = new KnowledgeGraph("s1", store, file);
        set.sync();

        set.formatFile(file, java.util.List.of());

        then(Files.readString(file)).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:s a ex:Class ; ex:p ex:o .
                """);
    }

    @Test void shouldConflictFormatWhenFileChangedExternally() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeGraph("s1", store, file);
        set.sync();
        Files.writeString(file, "@prefix ex: <https://ex/> .\nex:s ex:p ex:changed .\n");

        thenThrownBy(() -> set.formatFile(file, java.util.List.of()))
                .isInstanceOf(FileConflictException.class);
    }

    @Test void shouldFireChangeListenerOnExternalChange() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeGraph("s1", store, file);
        var fired = new java.util.ArrayList<Path>();
        set.setChangeListener(fired::add);
        set.sync();
        Files.writeString(file, "@prefix ex: <https://ex/> .\nex:s ex:p ex:changed .\n");

        set.sync();

        then(fired).containsExactly(file.toAbsolutePath().normalize());
    }

    @Test void shouldFireChangeListenerAfterOwnMutation() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeGraph("s1", store, file);
        var fired = new java.util.ArrayList<Path>();
        set.setChangeListener(fired::add);
        set.sync();

        set.addTriple(file, "ex:s", "ex:q", "ex:u");

        then(fired).containsExactly(file.toAbsolutePath().normalize());
    }

    @Test void shouldDropFileOnSyncWhenTombstoned() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var ds = new KnowledgeGraph("s1", store, file);
        var fired = new java.util.ArrayList<Path>();
        ds.setChangeListener(fired::add);
        ds.sync();
        store.deleteFile(file, "other-session");

        ds.sync();

        then(ds.files()).isEmpty();
        then(fired).contains(file.toAbsolutePath().normalize());
    }

    @Test void shouldUnloadAndLoadFile() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var ds = new KnowledgeGraph("s1", store, file);
        ds.sync();

        ds.unloadFile(file);
        then(ds.files()).isEmpty();
        ds.loadFile(file);
        then(ds.files()).containsExactly(file.toAbsolutePath().normalize());
    }

    @Test void shouldIncludeRemoteSourceInDatasetModel() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.serving("/remote.ttl", """
                @prefix ex: <https://ex/> .
                ex:r ex:p ex:o .
                """)) {
            var store = new GraphFileStore(dir);
            var set = new KnowledgeGraph("s1", store, file);
            set.addRemote(server.url("/remote.ttl"));

            var kg = set.toDataset();

            then(kg.getDefaultModel().size()).isEqualTo(2);
        }
    }

    @Test void shouldFollowOwlImportsWhenAddingRemote() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.serving(Map.of(
                "/a.ttl", base -> """
                        @prefix ex: <https://ex/> .
                        @prefix owl: <http://www.w3.org/2002/07/owl#> .
                        <https://ex/onto> owl:imports <%s/b.ttl> .
                        ex:a ex:p ex:o .
                        """.formatted(base),
                "/b.ttl", base -> """
                        @prefix ex: <https://ex/> .
                        ex:b ex:p ex:o .
                        """))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            kg.addRemote(server.url("/a.ttl"));

            then(kg.remotes()).hasSize(2);
            // local file + a.ttl (import + data triple) + b.ttl
            then(kg.toDataset().getDefaultModel().size()).isEqualTo(4);
        }
    }

    @Test void shouldFollowOwlImportsTransitively() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.serving(Map.of(
                "/a.ttl", base -> """
                        @prefix owl: <http://www.w3.org/2002/07/owl#> .
                        <https://ex/a> owl:imports <%s/b.ttl> .
                        """.formatted(base),
                "/b.ttl", base -> """
                        @prefix owl: <http://www.w3.org/2002/07/owl#> .
                        <https://ex/b> owl:imports <%s/c.ttl> .
                        """.formatted(base),
                "/c.ttl", base -> """
                        @prefix ex: <https://ex/> .
                        ex:c ex:p ex:o .
                        """))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            kg.addRemote(server.url("/a.ttl"));

            then(kg.remotes()).hasSize(3);
            // local file + a.ttl (import) + b.ttl (import) + c.ttl (data triple)
            then(kg.toDataset().getDefaultModel().size()).isEqualTo(4);
        }
    }

    @Test void shouldNotLoopOnImportCycles() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.serving(Map.of(
                "/a.ttl", base -> """
                        @prefix owl: <http://www.w3.org/2002/07/owl#> .
                        <https://ex/a> owl:imports <%s/b.ttl> .
                        """.formatted(base),
                "/b.ttl", base -> """
                        @prefix owl: <http://www.w3.org/2002/07/owl#> .
                        <https://ex/b> owl:imports <%s/a.ttl> .
                        """.formatted(base)))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            kg.addRemote(server.url("/a.ttl"));

            then(kg.remotes()).hasSize(2);
        }
    }

    @Test void shouldFailClearlyWhenImportTargetIsMissing() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.serving(Map.of(
                "/a.ttl", base -> """
                        @prefix owl: <http://www.w3.org/2002/07/owl#> .
                        <https://ex/a> owl:imports <%s/missing.ttl> .
                        """.formatted(base)))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            thenThrownBy(() -> kg.addRemote(server.url("/a.ttl")))
                    .isInstanceOf(RemoteFetchException.class)
                    .hasMessageContaining("/missing.ttl");
        }
    }

    @Test void shouldRespectMaxFilesParameterOnImports() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.serving(Map.of(
                "/a.ttl", base -> """
                        @prefix owl: <http://www.w3.org/2002/07/owl#> .
                        <https://ex/a> owl:imports <%s/b.ttl> .
                        """.formatted(base),
                "/b.ttl", base -> """
                        @prefix ex: <https://ex/> .
                        ex:b ex:p ex:o .
                        """))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            thenThrownBy(() -> kg.addRemote(server.url("/a.ttl"), 1, 1024 * 1024))
                    .isInstanceOf(RemoteFetchException.class)
                    .hasMessageContaining("owl:imports");

            var kg2 = new KnowledgeGraph("s2", store, file);
            kg2.addRemote(server.url("/a.ttl"), 10, 1024 * 1024);
            then(kg2.remotes()).hasSize(2);
        }
    }

    @Test void shouldRejectOversizedRemoteFile() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.serving(Map.of(
                "/big.ttl", base -> """
                        @prefix ex: <https://ex/> .
                        ex:b ex:p ex:o .
                        """))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            thenThrownBy(() -> kg.addRemote(server.url("/big.ttl"), 100, 10))
                    .isInstanceOf(RemoteFetchException.class)
                    .hasMessageContaining("larger than");

            var kg2 = new KnowledgeGraph("s2", store, file);
            kg2.addRemote(server.url("/big.ttl"), 100, 1024 * 1024);
            then(kg2.remotes()).hasSize(1);
        }
    }

    @Test void shouldFollowAlternateTurtleLinkFromHtmlLandingPage() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.servingRaw(Map.of(
                "/", base -> FakeTtlServer.Served.html("""
                        <!DOCTYPE html>
                        <html><head>
                        <link rel="alternate" type="text/turtle" href="%s/onto.ttl" title="ontology" />
                        </head><body>landing</body></html>
                        """.formatted(base)),
                "/onto.ttl", base -> FakeTtlServer.Served.turtle("""
                        @prefix ex: <https://ex/> .
                        ex:o ex:p ex:v .
                        """)))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            kg.addRemote(server.url("/"));

            then(kg.remotes()).hasSize(1);
            then(kg.remotes().getFirst().uri().toString()).endsWith("/onto.ttl");
            then(kg.toDataset().getDefaultModel().size()).isEqualTo(2);
        }
    }

    @Test void shouldLoadAllTurtleAnchorLinksWhenNoAlternateLink() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.servingRaw(Map.of(
                "/", base -> FakeTtlServer.Served.html("""
                        <html><body>
                        <a href="%s/a.ttl">strategic</a>
                        <a href="/b.ttl">tactical</a>
                        </body></html>
                        """.formatted(base)),
                "/a.ttl", base -> FakeTtlServer.Served.turtle("@prefix ex: <https://ex/> . ex:a ex:p ex:o ."),
                "/b.ttl", base -> FakeTtlServer.Served.turtle("@prefix ex: <https://ex/> . ex:b ex:p ex:o .")))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            kg.addRemote(server.url("/"));

            then(kg.remotes()).hasSize(2);
            then(kg.toDataset().getDefaultModel().size()).isEqualTo(3);
        }
    }

    @Test void shouldFailWhenHtmlPageHasNoTurtleLinks() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.servingRaw(Map.of(
                "/", base -> FakeTtlServer.Served.html("<html><body>no graphs here</body></html>")))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            thenThrownBy(() -> kg.addRemote(server.url("/")))
                    .isInstanceOf(RemoteFetchException.class)
                    .hasMessageContaining("no Turtle");
        }
    }

    @Test void shouldFollowContentNegotiationRedirect() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.servingRaw(Map.of(
                "/onto", base -> FakeTtlServer.Served.redirect(base + "/real.ttl"),
                "/real.ttl", base -> FakeTtlServer.Served.turtle("""
                        @prefix ex: <https://ex/> .
                        ex:o ex:p ex:v .
                        """)))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            kg.addRemote(server.url("/onto"));

            then(kg.remotes()).hasSize(1);
            // the remote keeps the requested URL, not the post-redirect one
            then(kg.remotes().getFirst().uri().toString()).endsWith("/onto");
            then(kg.toDataset().getDefaultModel().size()).isEqualTo(2);
        }
    }

    @Test void shouldFollowRedirectWhenServerNegotiatesTurtleViaAcceptHeader() throws Exception {
        var file = writeGraph();
        try (var server = FakeTtlServer.servingReq(Map.of(
                // w3id-style content negotiation: 303 to the TTL only for turtle-capable clients
                "/onto", req -> req.accept() != null && req.accept().contains("text/turtle")
                        ? FakeTtlServer.Served.redirect(req.base() + "/onto.ttl")
                        : FakeTtlServer.Served.html("<html><body>landing</body></html>"),
                "/onto.ttl", req -> FakeTtlServer.Served.turtle("""
                        @prefix ex: <https://ex/> .
                        ex:o ex:p ex:v .
                        """)))) {
            var store = new GraphFileStore(dir);
            var kg = new KnowledgeGraph("s1", store, file);

            kg.addRemote(server.url("/onto"));

            then(kg.remotes()).hasSize(1);
            then(kg.remotes().getFirst().uri().toString()).endsWith("/onto");
            then(kg.toDataset().getDefaultModel().size()).isEqualTo(2);
        }
    }

    @Test void shouldRemoveFileWithConflictCheck() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var ds = new KnowledgeGraph("s1", store, file);
        ds.sync();
        Files.writeString(file, "ex:s ex:p ex:external .\n"); // stale now

        thenThrownBy(() -> ds.removeFile(file, "test-session")).isInstanceOf(FileConflictException.class);
        then(Files.exists(file)).isTrue();

        ds.sync(); // re-read clears the conflict
        ds.removeFile(file, "test-session");
        then(Files.exists(file)).isFalse();
        then(store.isMarkedDeleted(file)).isTrue();
        then(ds.files()).isEmpty();
    }
}
