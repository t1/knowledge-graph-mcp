package dev.kg.turtle;

import java.util.List;

/** One predicate with its objects, keeping raw source text for every part. */
public record PredicateObject(Term predicate, List<Term> objects) {
}
