package dev.kg.store;

import dev.kg.turtle.TurtleDocument;

import java.nio.file.Path;

/** A loaded graph file: its parsed tree plus the file state it was loaded at. */
public record LoadedFile(Path path, TurtleDocument document, FileState state) {
}
