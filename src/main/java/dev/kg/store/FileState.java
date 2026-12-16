package dev.kg.store;

import java.nio.file.attribute.FileTime;

/** File identity for change detection: mtime AND size (mtime alone can miss same-tick writes). */
public record FileState(FileTime mtime, long size) {
}
