package dev.kg.store;

import org.apache.jena.query.Dataset;
import org.apache.jena.query.DatasetFactory;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.update.UpdateExecutionFactory;
import org.apache.jena.update.UpdateFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static java.nio.file.Files.exists;

/**
 * A named knowledge graph (kg): a working collection of graph files loaded into
 * memory, owned by one MCP session. Tracks per-file
 * freshness ({@code lastSyncedMtime}); mutations conflict-abort when a file changed
 * on disk since the kg last synced it. Reads always use the freshest shared tree.
 */
public class KnowledgeGraph {

    private final String name;
    private final GraphFileStore store;
    private final List<Path> files;
    private final List<RemoteFile> remotes = new CopyOnWriteArrayList<>();
    private final Map<Path, FileState> lastSynced = new HashMap<>();
    private Consumer<Path> changeListener = _ -> {};

    public KnowledgeGraph(String name, GraphFileStore store, Path... files) {
        this.name = name;
        this.store = store;
        this.files = new CopyOnWriteArrayList<>(
                Arrays.stream(files).map(this::normalize).toList());
    }

    public String name() {
        return name;
    }

    public List<Path> files() {
        return files;
    }

    /** Remote (URL) files of this kg. Read-only snapshots fetched at load time. */
    public List<RemoteFile> remotes() {
        return remotes;
    }

    /** Fetches with the loader's default limits. See {@link #addRemote(String, int, long)}. */
    public void addRemote(String url) {
        remotes.addAll(store.loadUrl(url));
    }

    /** Fetches a remote Turtle file from a URL, following owl:imports recursively, and adds them to this kg (read-only). */
    public void addRemote(String url, int maxFiles, long maxBytes) {
        remotes.addAll(store.loadUrl(url, maxFiles, maxBytes));
    }

    /** Finds a remote file of this kg by its URL. */
    public Optional<RemoteFile> remote(String url) {
        return remotes.stream().filter(r -> r.uri().toString().equals(url)).findFirst();
    }

    /** Removes a remote file from this kg (the remote resource is untouched). */
    public void unloadRemote(String url) {
        remotes.removeIf(r -> r.uri().toString().equals(url));
    }

    /** Registers a listener fired whenever a file of this kg changed (externally or by our own write). */
    public void setChangeListener(Consumer<Path> listener) {
        this.changeListener = listener;
    }

    /** Reloads files whose state (mtime+size) changed and marks the kg synced up to now. */
    public void sync() {
        for (var file : files) {
            var normalized = normalize(file);
            if (!exists(normalized) && store.isMarkedDeleted(normalized)) {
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

    /** Adds an existing file to this kg, marked synced at its current state. */
    public void loadFile(Path file) {
        var normalized = normalize(file);
        if (!files.contains(normalized)) files.add(normalized);
        lastSynced.put(normalized, store.state(file));
    }

    /** Removes a file from this kg without touching it on disk. */
    public void unloadFile(Path file) {
        var normalized = normalize(file);
        files.remove(normalized);
        lastSynced.remove(normalized);
    }

    /**
     * Deletes a file from disk (with tombstone) and unloads it from this kg.
     * Conflict-aborts if the file changed on disk since this kg last synced it.
     */
    public void removeFile(Path file, String actor) {
        withLockedFile(file, loaded -> {
            store.deleteFile(file, actor);
            unloadFile(file);
        });
    }

    /**
     * Adds a triple to a file in this kg. Conflict-aborts if the file changed on
     * disk since this kg last synced it.
     */
    public void addTriple(Path file, String subject, String predicate, String object) {
        withLockedFile(file, loaded -> {
            loaded.document().addTriple(subject, predicate, object);
            store.save(file, loaded);
            lastSynced.put(normalize(file), store.state(file));
        });
    }

    /**
     * Removes a triple from a file in this kg.
     *
     * @return true if the triple was present
     */
    public boolean removeTriple(Path file, String subject, String predicate, String object) {
        var removed = new AtomicBoolean();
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
    private void withLockedFile(Path file, Consumer<LoadedFile> action) {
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

    private Path normalize(Path file) {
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

    /** Result of applying a SPARQL UPDATE: how many triples were added and removed. */
    public record UpdateOutcome(int added, int removed) {
    }

    /**
     * Applies a SPARQL UPDATE to the kg. The update runs against the union Jena
     * model; the before/after diff is then replayed through the trivia-preserving tree
     * mutations, so comments, whitespace and ordering survive. Removals are applied to
     * the file that contains the triple; additions go to the file that already holds the
     * subject, or to the first file of the kg. Conflict-aborts (before changing
     * anything) if any file changed on disk since this kg last synced it.
     */
    public UpdateOutcome applyUpdate(String updateQuery) {
        // conflict-abort up front if any file changed since last sync (do NOT sync first —
        // syncing would silently absorb the external change and defeat the conflict check)
        for (var file : files) {
            var synced = lastSynced.get(normalize(file));
            if (synced == null || !exists(normalize(file))
                    || store.hasChangedSince(file, synced)) {
                throw new FileConflictException("file changed since last sync: " + file);
            }
        }
        var dataset = DatasetFactory.create();
        var model = dataset.getDefaultModel();
        for (var file : files) {
            model.add(store.load(file).document().toJenaModel());
        }
        var before = ModelFactory.createDefaultModel().add(model);
        UpdateExecutionFactory.create(UpdateFactory.create(updateQuery), dataset).execute();
        var added = model.difference(before).listStatements().toList();
        var removed = before.difference(model).listStatements().toList();

        if (!added.isEmpty() && files.isEmpty()) {
            throw new IllegalStateException("cannot add triples: kg has no files");
        }

        var removedCount = 0;
        for (var statement : removed) {
            for (var file : files) {
                if (store.load(file).document().containsJenaStatement(statement)) {
                    withLockedFile(file, loaded -> {
                        if (loaded.document().removeJenaStatement(statement)) {
                            store.save(file, loaded);
                            lastSynced.put(normalize(file), store.state(file));
                        }
                    });
                    removedCount++;
                    break;
                }
            }
        }

        var addedCount = 0;
        for (var statement : added) {
            Path target = null;
            for (var file : files) {
                var fileModel = store.load(file).document().toJenaModel();
                if (fileModel.contains(statement.getSubject(), (Property) null, (RDFNode) null)) {
                    target = file;
                    break;
                }
            }
            if (target == null) target = files.getFirst();
            var file = target;
            withLockedFile(file, loaded -> {
                loaded.document().addJenaStatement(statement);
                store.save(file, loaded);
                lastSynced.put(normalize(file), store.state(file));
            });
            addedCount++;
        }
        return new UpdateOutcome(addedCount, removedCount);
    }

    /** The kg's data as a Jena {@code Dataset} — the only place that term is used: union of all files in the default graph. */
    public Dataset toDataset() {
        sync();
        var dataset = DatasetFactory.create();
        var model = dataset.getDefaultModel();
        for (var file : files) {
            model.add(store.load(file).document().toJenaModel());
        }
        for (var remote : remotes) {
            model.add(remote.document().toJenaModel());
        }
        return dataset;
    }
}
