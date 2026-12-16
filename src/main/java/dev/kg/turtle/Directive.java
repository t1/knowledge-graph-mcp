package dev.kg.turtle;

/**
 * A directive such as {@code @prefix}/{@code @base}. Keeps the raw source text;
 * {@code prefix}/{@code iri} are set for @prefix directives, null otherwise.
 */
public record Directive(String raw, String prefix, String iri) implements TurtleItem {
}
