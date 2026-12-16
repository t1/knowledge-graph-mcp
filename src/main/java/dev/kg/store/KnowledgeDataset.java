package dev.kg.store;

import org.apache.jena.query.Dataset;
import org.apache.jena.query.DatasetFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A named working set of graph files, owned by one MCP session. Tracks per-file
 * freshness ({@code lastSyncedMtime}); mutations conflict-abort when a file changed
 * on disk since the set last synced it. Reads always use the freshest shared tree.
 */
public class KnowledgeDataset {

    private final String name;
    private final GraphFileStore store;
    private final List<Path> files;
    private final Map<Path, FileState> lastSynced = new HashMap<>();
    private java.util.function.Consumer<Path> changeListener = _ -> {};

    public KnowledgeDataset(String name, GraphFileStore store, Path... files) {
        this.name = name;
        this.store = store;
        this.files = new java.util.concurrent.CopyOnWriteArrayList<>(
                java.util.Arrays.stream(files).map(this::normalize).toList());
    }

    public String name() {
        return name;
    }

    public List<Path> files() {
        return files;
    }

    /** Registers a listener fired whenever a file of this set changed (externally or by our own write). */
    public void setChangeListener(java.util.function.Consumer<Path> listener) {
        this.changeListener = listener;
    }

    /** Reloads files whose state (mtime+size) changed and marks the dataset synced up to now. */
    public void sync() {
        for (var file : files) {
            var normalized = normalize(file);
            if (!java.nio.file.Files.exists(normalized) && store.isMarkedDeleted(normalized)) {
                files.remove(normalized);
                lastSynced.remove(normalized);
                changeListener.accept(normalized);
                continue;
            }
            var loaded = store.load(file);
            if (store.hasChangedSince(file, loaded.state())) {
                loaded = store.reload(file);
                changeListener.accept(normalized);
            }
            lastSynced.put(normalized, loaded.state());
        }
    }

    /** Adds an existing file to this dataset, marked synced at its current state. */
    public void loadFile(Path file) {
        var normalized = normalize(file);
        if (!files.contains(normalized)) files.add(normalized);
        lastSynced.put(normalized, store.state(file));
    }

    /** Removes a file from this dataset without touching it on disk. */
    public void unloadFile(Path file) {
        var normalized = normalize(file);
        files.remove(normalized);
        lastSynced.remove(normalized);
    }

    /**
     * Deletes a file from disk (with tombstone) and unloads it from this dataset.
     * Conflict-aborts if the file changed on disk since this dataset last synced it.
     */
    @SuppressWarnings("unused")
    public void removeFile(Path file, String actor) {
        withLockedFile(file, loaded -> {
            store.deleteFile(file, actor);
            unloadFile(file);
        });
    }

    /**
     * Adds a triple to a file in this set. Conflict-aborts if the file changed on
     * disk since this set last synced it.
     */
    public void addTriple(Path file, String subject, String predicate, String object) {
        withLockedFile(file, loaded -> {
            loaded.document().addTriple(subject, predicate, object);
            store.save(file, loaded);
            lastSynced.put(normalize(file), store.state(file));
        });
    }

    /**
     * Removes a triple from a file in this set.
     *
     * @return true if the triple was present
     */
    public boolean removeTriple(Path file, String subject, String predicate, String object) {
        var removed = new java.util.concurrent.atomic.AtomicBoolean();
        withLockedFile(file, loaded -> {
            removed.set(loaded.document().removeTriple(subject, predicate, object));
            if (removed.get()) {
                store.save(file, loaded);
                lastSynced.put(normalize(file), store.state(file));
            }
        });
        return removed.get();
    }

    /**
     * Runs the action with the file's in-process and cross-process locks held and
     * freshness verified. Conflict-aborts if the file changed since the last sync.
     */
    private void withLockedFile(Path file, java.util.function.Consumer<LoadedFile> action) {
        var lock = store.lockFor(file);
        lock.lock();
        try (var sidecar = store.acquireSidecarLock(file)) {
            if (sidecar == null) throw new FileConflictException("file is locked by another process: " + file);
            var synced = lastSynced.get(normalize(file));
            if (synced == null || store.hasChangedSince(file, synced)) {
                throw new FileConflictException("file changed since last sync: " + file);
            }
            action.accept(store.load(file));
            changeListener.accept(normalize(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            lock.unlock();
        }
    }

    private java.nio.file.Path normalize(Path file) {
        return file.toAbsolutePath().normalize();
    }

    /** Canonicalizes a file; predicate-objects are ordered: {@code a} first, then {@code predicateOrder}, then alphabetically. */
    public void formatFile(Path file, List<String> predicateOrder) {
        withLockedFile(file, loaded -> {
            loaded.document().format(predicateOrder);
            store.save(file, loaded);
            lastSynced.put(normalize(file), store.state(file));
        });
    }

    /** Appends a comment line at the end of a file. */
    public void addComment(Path file, String comment) {
        withLockedFile(file, loaded -> {
            loaded.document().addComment(comment);
            store.save(file, loaded);
            lastSynced.put(normalize(file), store.state(file));
        });
    }

    /** The set's data as a Jena dataset: union of all files in the default graph. */
    public Dataset toDataset() {
        sync();
        var dataset = DatasetFactory.create();
        var model = dataset.getDefaultModel();
        for (var file : files) {
            model.add(store.load(file).document().toJenaModel());
        }
        return dataset;
    }
}
