package dev.kg.store;

import dev.kg.turtle.TurtleDocument;

import java.net.URI;

/** A graph loaded from a remote URL. Read-only: there is no local file to mutate. */
public record RemoteFile(URI uri, TurtleDocument document) {
}
