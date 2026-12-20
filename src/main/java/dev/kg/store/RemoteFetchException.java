package dev.kg.store;

/** A remote graph URL could not be fetched or parsed. */
public class RemoteFetchException extends RuntimeException {

    public RemoteFetchException(String message) {
        super(message);
    }

    public RemoteFetchException(String message, Throwable cause) {
        super(message, cause);
    }
}
