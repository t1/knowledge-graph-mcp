package dev.kg.store;

import dev.kg.turtle.TurtleDocument;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Loads and saves graph files. Tracks mtimes for change detection and combines an
 * in-process lock with a cross-process sidecar {@code .lock} file: the sidecar is
 * created exclusively (O_EXCL), removed on release, and a sidecar left behind by a
 * dead process is reclaimed automatically.
 */
public class GraphFileStore {

    private final Path root;
    private final UrlGraphLoader urlLoader = new UrlGraphLoader();
    private final Map<Path, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final Map<Path, LoadedFile> loaded = new ConcurrentHashMap<>();

    public GraphFileStore(Path root) {
        this.root = root;
    }

    /** Fetches with the loader's default limits. See {@link #loadUrl(String, int, long)}. */
    public List<RemoteFile> loadUrl(String url) {
        return urlLoader.fetch(url);
    }

    /** Fetches and parses a remote Turtle file plus its transitive owl:imports (read-only, not backed by local files). */
    public List<RemoteFile> loadUrl(String url, int maxFiles, long maxBytes) {
        return urlLoader.fetch(url, maxFiles, maxBytes);
    }

    public Path root() {
        return root;
    }

    public LoadedFile load(Path file) {
        var path = normalize(file);
        return loaded.computeIfAbsent(path, this::readFile);
    }

    /** Re-reads a file from disk, replacing the cached tree (external change). */
    public LoadedFile reload(Path file) {
        var path = normalize(file);
        var fresh = readFile(path);
        loaded.put(path, fresh);
        return fresh;
    }

    private LoadedFile readFile(Path path) {
        try {
            var text = Files.readString(path);
            return new LoadedFile(path, TurtleDocument.parse(text), state(path));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void save(Path file, LoadedFile loadedFile) {
        var path = normalize(file);
        try {
            // temp file next to the target so the ATOMIC_MOVE stays on one filesystem
        // (files outside the data root would break a root-relative temp file)
        var tmp = Files.createTempFile(path.getParent(), ".tmp-", ".ttl");
            Files.writeString(tmp, loadedFile.document().render());
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            loaded.put(path, new LoadedFile(path, loadedFile.document(), state(path)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Current mtime+size of a file. */
    public FileState state(Path file) {
        try {
            var path = normalize(file);
            return new FileState(Files.getLastModifiedTime(path), Files.size(path));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public boolean hasChangedSince(Path file, FileState known) {
        return !state(file).equals(known);
    }

    /** Tombstone marker path for a deleted file: {@code <file>.deleted}. */
    public Path deletedMarker(Path file) {
        var path = normalize(file);
        return path.resolveSibling(path.getFileName() + ".deleted");
    }

    /** True if the file was intentionally deleted (tombstone exists), not merely missing. */
    public boolean isMarkedDeleted(Path file) {
        return Files.exists(deletedMarker(file));
    }

    public void clearDeletedMarker(Path file) {
        try {
            Files.deleteIfExists(deletedMarker(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Deletes a file atomically-ish: writes a tombstone first, then removes the file. */
    public void deleteFile(Path file, String actor) {
        var path = normalize(file);
        try {
            Files.writeString(deletedMarker(path),
                    java.time.Instant.now() + " deleted by " + actor + "\n");
            Files.delete(path);
            loaded.remove(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** In-process lock for a file, shared by all kgs in this server process. */
    public ReentrantLock lockFor(Path file) {
        return locks.computeIfAbsent(normalize(file), _ -> new ReentrantLock());
    }

    /**
     * Cross-process exclusive lock via the sidecar {@code <file>.lock}, created with
     * {@code CREATE_NEW} so exactly one process can create it. The file records the
     * owner's PID, hostname and process start time; a sidecar whose owner no longer
     * runs (same host, PID gone or reused) is stale and reclaimed. Released by
     * deleting the sidecar, so no lock files are left behind.
     *
     * @return the lock, or null if a live process holds it
     * @throws FileConflictException if this JVM already holds the lock
     */
    public SidecarLock acquireSidecarLock(Path file) throws IOException {
        var lockFile = normalize(file).resolveSibling(normalize(file).getFileName() + ".lock");
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                Files.writeString(lockFile, lockContent(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return new SidecarLock(lockFile);
            } catch (FileAlreadyExistsException e) {
                var owner = readLockOwner(lockFile);
                if (owner == null) {
                    // empty/corrupt sidecar: only reclaim once it is old enough that no
                    // process can still be between create and writing its metadata
                    if (Files.getLastModifiedTime(lockFile).toMillis() < System.currentTimeMillis() - 5000) {
                        Files.deleteIfExists(lockFile);
                        continue;
                    }
                    return null;
                }
                if (!owner.host().equals(LOCAL_HOST)) return null; // remote owner: liveness not verifiable
                if (owner.pid() == ProcessHandle.current().pid())
                    throw new FileConflictException("file lock already held in this process: " + file);
                if (isAlive(owner)) return null;
                // stale owner: delete only if the content is still the stale one we read,
                // so a lock freshly taken by another process is never removed
                if (owner.equals(readLockOwner(lockFile))) Files.deleteIfExists(lockFile);
            }
        }
        return null;
    }

    /** A held sidecar lock; closing deletes the sidecar file. */
    public record SidecarLock(Path lockFile) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            Files.deleteIfExists(lockFile);
        }
    }

    private record LockOwner(long pid, String host, Long startMillis) {
    }

    private static final String LOCAL_HOST = localHost();

    private static String localHost() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "";
        }
    }

    private String lockContent() {
        var current = ProcessHandle.current();
        var start = current.info().startInstant().map(s -> "start=" + s.toEpochMilli()).orElse("start=unknown");
        return "pid=" + current.pid() + "\nhost=" + LOCAL_HOST + "\n" + start + "\n";
    }

    private LockOwner readLockOwner(Path lockFile) {
        try {
            Long pid = null;
            String host = null;
            Long start = null;
            for (var line : Files.readAllLines(lockFile)) {
                var idx = line.indexOf('=');
                if (idx < 0) continue;
                var value = line.substring(idx + 1);
                switch (line.substring(0, idx)) {
                    case "pid" -> pid = Long.parseLong(value);
                    case "host" -> host = value;
                    case "start" -> start = value.equals("unknown") ? null : Long.parseLong(value);
                }
            }
            if (pid == null || host == null) return null;
            return new LockOwner(pid, host, start);
        } catch (IOException | NumberFormatException e) {
            return null;
        }
    }

    /** True if the owner process still runs. PID reuse is ruled out via the recorded start time. */
    private boolean isAlive(LockOwner owner) {
        var handle = ProcessHandle.of(owner.pid());
        if (handle.isEmpty()) return false;
        if (owner.startMillis() == null) return true; // no start info recorded: existence is the best signal
        var actual = handle.get().info().startInstant().map(Instant::toEpochMilli).orElse(null);
        return actual == null || actual.equals(owner.startMillis());
    }

    private Path normalize(Path file) {
        return file.toAbsolutePath().normalize();
    }
}
