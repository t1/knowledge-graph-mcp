package dev.kg.mcp;

import dev.kg.store.GraphFileStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.file.Path;

/** CDI wiring: the graph file store rooted at the configured data directory. */
@ApplicationScoped
public class KgBeans {

    @Produces
    @ApplicationScoped
    GraphFileStore graphFileStore(@ConfigProperty(name = "kg.data.root", defaultValue = "data") String root) {
        return new GraphFileStore(Path.of(root));
    }

    @Produces
    @ApplicationScoped
    DatasetRegistry setRegistry() {
        return new DatasetRegistry();
    }
}
