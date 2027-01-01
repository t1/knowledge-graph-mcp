package test.unit;

import dev.kg.store.FileConflictException;
import dev.kg.store.GraphFileStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.BDDAssertions.then;
import static org.assertj.core.api.BDDAssertions.thenThrownBy;

class GraphFileStoreTest {

    @TempDir Path dir;

    @Test void shouldLoadFileIntoTreeAndRenderIdentically() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, """
                # header
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);
        var store = new GraphFileStore(dir);

        var loaded = store.load(file);

        then(loaded.document().render()).isEqualTo(Files.readString(file));
        then(loaded.document().statements()).hasSize(1);
    }

    @Test void shouldSaveAtomically() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, "@prefix ex: <https://ex/> .\n");
        var store = new GraphFileStore(dir);
        var loaded = store.load(file);

        loaded.document().addTriple("ex:s", "ex:p", "ex:o");
        store.save(file, loaded);

        then(Files.readString(file)).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);
        then(store.state(file)).isEqualTo(store.load(file).state());
    }

    @Test void shouldDetectExternalModificationByMtime() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, "ex:s ex:p ex:o .\n");
        var store = new GraphFileStore(dir);
        var loaded = store.load(file);

        Files.writeString(file, "ex:s ex:p ex:other .\n");

        then(store.hasChangedSince(file, loaded.state())).isTrue();
    }

    @Test void shouldDetectChangeWhenOnlySizeDiffers() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, "ex:s ex:p ex:o .\n");
        var store = new GraphFileStore(dir);
        var loaded = store.load(file);
        var state = loaded.state();
        Files.writeString(file, "ex:s ex:p ex:changed .\n");
        Files.setLastModifiedTime(file, state.mtime()); // same mtime, different size

        then(store.hasChangedSince(file, state)).isTrue();
    }

    @Test void shouldLockViaSidecarFile() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, "ex:s ex:p ex:o .\n");
        var store = new GraphFileStore(dir);

        try (var held = store.acquireSidecarLock(file)) {
            then(held).isNotNull();
            then(Files.exists(dir.resolve("a.ttl.lock"))).isTrue();
            thenThrownBy(() -> store.acquireSidecarLock(file))
                    .isInstanceOf(FileConflictException.class)
                    .hasMessageContaining("already held in this process");
        }
        // released by deleting the sidecar — nothing left behind
        then(Files.exists(dir.resolve("a.ttl.lock"))).isFalse();
    }

    @Test void shouldReportConflictWhenHeldByLiveProcess() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, "ex:s ex:p ex:o .\n");
        var store = new GraphFileStore(dir);
        var sleeper = new ProcessBuilder("sleep", "30").start();
        try {
            writeLockFile(dir.resolve("a.ttl.lock"), sleeper.pid());

            then(store.acquireSidecarLock(file)).isNull();
            // a foreign live lock is left untouched
            then(Files.exists(dir.resolve("a.ttl.lock"))).isTrue();
        } finally {
            sleeper.destroyForcibly();
        }
    }

    @Test void shouldRecoverStaleLockFromDeadProcess() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, "ex:s ex:p ex:o .\n");
        var store = new GraphFileStore(dir);
        var shortLived = new ProcessBuilder("true").start();
        shortLived.waitFor();
        writeLockFile(dir.resolve("a.ttl.lock"), shortLived.pid());

        try (var held = store.acquireSidecarLock(file)) {
            then(held).isNotNull();
            // the stale sidecar was replaced by one naming this process
            then(Files.readString(dir.resolve("a.ttl.lock")))
                    .contains("pid=" + ProcessHandle.current().pid());
        }
        then(Files.exists(dir.resolve("a.ttl.lock"))).isFalse();
    }

    private static void writeLockFile(Path lockFile, long pid) throws Exception {
        var start = ProcessHandle.of(pid).flatMap(p -> p.info().startInstant())
                .map(java.time.Instant::toEpochMilli).orElse(null);
        var host = java.net.InetAddress.getLocalHost().getHostName();
        Files.writeString(lockFile,
                "pid=" + pid + "\nhost=" + host + "\nstart=" + (start == null ? "unknown" : start) + "\n");
    }

    @Test void shouldDeleteWithTombstone() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, "ex:s ex:p ex:o .\n");
        var store = new GraphFileStore(dir);
        store.load(file);

        store.deleteFile(file, "session-a");

        then(Files.exists(file)).isFalse();
        then(store.isMarkedDeleted(file)).isTrue();
        then(Files.readString(store.deletedMarker(file))).contains("session-a");
    }

    @Test void shouldClearTombstone() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, "ex:s ex:p ex:o .\n");
        var store = new GraphFileStore(dir);
        store.deleteFile(file, "session-a");

        store.clearDeletedMarker(file);

        then(store.isMarkedDeleted(file)).isFalse();
    }
}
