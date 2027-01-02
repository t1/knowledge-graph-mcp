package dev.kg.mcp;

import dev.kg.store.GraphFileStore;

import java.nio.file.Path;

/** URI helpers for the kg:// resource scheme. Pure functions, unit-tested. */
public final class ResourceUris {

    private ResourceUris() {
    }

    public static String forFile(String kg, GraphFileStore store, Path file) {
        var relative = store.root().toAbsolutePath().normalize()
                .relativize(file.toAbsolutePath().normalize());
        return "kg://" + kg + "/file/" + relative;
    }

    /**
     * A kg:// resource URI is visible in resources/list only to sessions that own the kg
     * named in the URI and have the file in it — foreign kgs stay invisible.
     * Non-kg URIs (e.g. skill://) are not session-scoped and always visible.
     */
    public static boolean isVisibleTo(KgRegistry registry, GraphFileStore store,
                                    String connectionId, String uri) {
        if (uri == null || !uri.startsWith("kg://")) return true;
        var rest = uri.substring("kg://".length());
        var slash = rest.indexOf("/file/");
        if (slash <= 0) return false;
        var kg = rest.substring(0, slash);
        var file = store.root().resolve(rest.substring(slash + "/file/".length()))
                .toAbsolutePath().normalize();
        return registry.getKg(connectionId, kg)
                .map(ks -> ks.files().stream().anyMatch(f -> f.toAbsolutePath().normalize().equals(file)))
                .orElse(false);
    }
}
