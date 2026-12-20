package test.unit;

import dev.kg.store.FileConflictException;
import dev.kg.store.GraphFileStore;
import dev.kg.store.KnowledgeDataset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.BDDAssertions.then;
import static org.assertj.core.api.BDDAssertions.thenThrownBy;

class KnowledgeDatasetTest {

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
        var set = new KnowledgeDataset("s1", store, file);
        set.sync();

        set.addTriple(file, "ex:s", "ex:q", "ex:u");

        then(Files.readString(file)).contains("ex:q ex:u");
    }

    @Test void shouldConflictWhenFileChangedExternally() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeDataset("s1", store, file);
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
        var set = new KnowledgeDataset("s1", store, file);
        set.sync();

        var dataset = set.toDataset();

        then(dataset.getDefaultModel().size()).isEqualTo(1);
    }

    @Test void shouldFormatFileWithPredicateOrder() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, """
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o ; a ex:Class .
                """);
        var store = new GraphFileStore(dir);
        var set = new KnowledgeDataset("s1", store, file);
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
        var set = new KnowledgeDataset("s1", store, file);
        set.sync();
        Files.writeString(file, "@prefix ex: <https://ex/> .\nex:s ex:p ex:changed .\n");

        thenThrownBy(() -> set.formatFile(file, java.util.List.of()))
                .isInstanceOf(FileConflictException.class);
    }

    @Test void shouldFireChangeListenerOnExternalChange() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeDataset("s1", store, file);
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
        var set = new KnowledgeDataset("s1", store, file);
        var fired = new java.util.ArrayList<Path>();
        set.setChangeListener(fired::add);
        set.sync();

        set.addTriple(file, "ex:s", "ex:q", "ex:u");

        then(fired).containsExactly(file.toAbsolutePath().normalize());
    }

    @Test void shouldDropFileOnSyncWhenTombstoned() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var ds = new KnowledgeDataset("s1", store, file);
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
        var ds = new KnowledgeDataset("s1", store, file);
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
            var set = new KnowledgeDataset("s1", store, file);
            set.addRemote(server.url("/remote.ttl"));

            var dataset = set.toDataset();

            then(dataset.getDefaultModel().size()).isEqualTo(2);
        }
    }

    @Test void shouldRemoveFileWithConflictCheck() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var ds = new KnowledgeDataset("s1", store, file);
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
