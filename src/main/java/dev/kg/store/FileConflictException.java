package dev.kg.store;

/** Thrown when a mutation is attempted on a file that changed since the kg last synced it. */
public class FileConflictException extends RuntimeException {
    public FileConflictException(String message) {
        super(message);
    }
}
