package test.unit;

import dev.kg.store.FileConflictException;
import dev.kg.store.GraphFileStore;
import dev.kg.store.KnowledgeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.BDDAssertions.then;
import static org.assertj.core.api.BDDAssertions.thenThrownBy;

class KnowledgeSetTest {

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
        var set = new KnowledgeSet("s1", store, file);
        set.sync();

        set.addTriple(file, "ex:s", "ex:q", "ex:u");

        then(Files.readString(file)).contains("ex:q ex:u");
    }

    @Test void shouldConflictWhenFileChangedExternally() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeSet("s1", store, file);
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
        var set = new KnowledgeSet("s1", store, file);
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
        var set = new KnowledgeSet("s1", store, file);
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
        var set = new KnowledgeSet("s1", store, file);
        set.sync();
        Files.writeString(file, "@prefix ex: <https://ex/> .\nex:s ex:p ex:changed .\n");

        thenThrownBy(() -> set.formatFile(file, java.util.List.of()))
                .isInstanceOf(FileConflictException.class);
    }

    @Test void shouldFireChangeListenerOnExternalChange() throws Exception {
        var file = writeGraph();
        var store = new GraphFileStore(dir);
        var set = new KnowledgeSet("s1", store, file);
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
        var set = new KnowledgeSet("s1", store, file);
        var fired = new java.util.ArrayList<Path>();
        set.setChangeListener(fired::add);
        set.sync();

        set.addTriple(file, "ex:s", "ex:q", "ex:u");

        then(fired).containsExactly(file.toAbsolutePath().normalize());
    }
}
