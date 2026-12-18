package dev.kg.mcp;

import dev.kg.store.GraphFileStore;

import java.nio.file.Path;

/** URI helpers for the kg:// resource scheme. Pure functions, unit-tested. */
public final class ResourceUris {

    private ResourceUris() {
    }

    public static String forFile(String set, GraphFileStore store, Path file) {
        var relative = store.root().toAbsolutePath().normalize()
                .relativize(file.toAbsolutePath().normalize());
        return "kg://set/" + set + "/file/" + relative;
    }

    /**
     * A kg:// resource URI is visible in resources/list only to sessions that own the set
     * named in the URI and have the file in it — foreign sets stay invisible.
     * Non-kg URIs (e.g. skill://) are not session-scoped and always visible.
     */
    public static boolean isVisibleTo(DatasetRegistry registry, GraphFileStore store,
                                    String connectionId, String uri) {
        if (uri == null || !uri.startsWith("kg://set/")) return true;
        var rest = uri.substring("kg://set/".length());
        var slash = rest.indexOf("/file/");
        if (slash <= 0) return false;
        var set = rest.substring(0, slash);
        var file = store.root().resolve(rest.substring(slash + "/file/".length()))
                .toAbsolutePath().normalize();
        return registry.getDataset(connectionId, set)
                .map(ks -> ks.files().stream().anyMatch(f -> f.toAbsolutePath().normalize().equals(file)))
                .orElse(false);
    }
}
