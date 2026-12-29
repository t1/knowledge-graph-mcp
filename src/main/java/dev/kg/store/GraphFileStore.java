package dev.kg.store;

import dev.kg.turtle.TurtleDocument;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Loads and saves graph files. Tracks mtimes for change detection and combines an
 * in-process lock with a cross-process sidecar {@code .lock} file.
 */
public class GraphFileStore {

    private final Path root;
    private final UrlGraphLoader urlLoader = new UrlGraphLoader();
    private final Map<Path, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final Map<Path, LoadedFile> loaded = new ConcurrentHashMap<>();

    public GraphFileStore(Path root) {
        this.root = root;
    }

    /** Fetches and parses a remote Turtle file (read-only, not backed by a local file). */
    public RemoteFile loadUrl(String url) {
        return urlLoader.fetch(url);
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

    /** In-process lock for a file, shared by all sets in this server process. */
    public ReentrantLock lockFor(Path file) {
        return locks.computeIfAbsent(normalize(file), _ -> new ReentrantLock());
    }

    /**
     * Cross-process exclusive lock on the sidecar {@code <file>.lock}.
     *
     * @return the lock, or null if another process holds it
     * @throws FileConflictException if this JVM already holds the lock via another channel
     */
    public FileLock acquireSidecarLock(Path file) throws IOException {
        var lockFile = normalize(file).resolveSibling(normalize(file).getFileName() + ".lock");
        var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            return channel.tryLock();
        } catch (OverlappingFileLockException e) {
            // same JVM already holds a lock on this file via another channel
            channel.close();
            throw new FileConflictException("file lock already held in this process: " + file);
        }
    }

    private Path normalize(Path file) {
        return file.toAbsolutePath().normalize();
    }
}
