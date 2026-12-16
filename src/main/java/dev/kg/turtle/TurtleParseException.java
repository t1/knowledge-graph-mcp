package dev.kg.turtle;

/** Thrown when Turtle source cannot be parsed into a {@link TurtleDocument}. */
public class TurtleParseException extends RuntimeException {
    public TurtleParseException(String message) {
        super(message);
    }
}
