package dev.kg.store;

import dev.kg.turtle.TurtleDocument;

import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

/** A loaded graph file: its parsed tree plus the mtime it was loaded at. */
public record LoadedFile(Path path, TurtleDocument document, FileTime mtime) {
}
