package dev.kg.manifest;

/** Thrown when a {@code knowledge-graph.yaml} manifest cannot be parsed. */
public class KgManifestException extends RuntimeException {

    public KgManifestException(String message) {
        super(message);
    }
}
