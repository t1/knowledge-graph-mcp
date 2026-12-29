package dev.kg.turtle;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** A triples statement: keeps its full raw source text plus the parsed structure. */
public final class Statement implements TurtleItem {

    private final Term subject;
    private final List<PredicateObject> predicateObjects;
    private String raw;

    Statement(Term subject, List<PredicateObject> predicateObjects, String raw) {
        this.subject = subject;
        this.predicateObjects = new ArrayList<>(predicateObjects);
        this.raw = raw;
    }

    public Term subject() {
        return subject;
    }

    public List<PredicateObject> predicateObjects() {
        return predicateObjects;
    }

    public String raw() {
        return raw;
    }

    /** Sorts predicate-objects: {@code a} first, then by given order, then alphabetically. */
    void sortPredicateObjects(List<String> order) {
        predicateObjects.sort(Comparator
                .comparingInt((PredicateObject predicateObject) -> rank(predicateObject.predicate().raw(), order))
                .thenComparing(predicateObject -> predicateObject.predicate().raw()));
        rebuildRaw();
    }

    private static int rank(String predicate, List<String> order) {
        if (predicate.equals("a")) return -1;
        var idx = order.indexOf(predicate);
        return idx >= 0 ? idx : order.size();
    }

    void addPredicateObjectRaw(String predicate, String object) {
        var dot = raw.lastIndexOf('.');
        var body = raw.substring(0, dot).stripTrailing();
        raw = body + " ; " + predicate + " " + object + " .";
        predicateObjects.add(new PredicateObject(new Term(predicate), List.of(new Term(object))));
    }

    boolean hasPredicateObject(String predicate, String object) {
        return predicateObjects.stream().anyMatch(predicateObject -> predicateObject.predicate().raw().equals(predicate)
                && predicateObject.objects().size() == 1 && predicateObject.objects().getFirst().raw().equals(object));
    }

    void removePredicateObject(String predicate, String object) {
        predicateObjects.removeIf(predicateObject -> predicateObject.predicate().raw().equals(predicate)
                && predicateObject.objects().size() == 1 && predicateObject.objects().getFirst().raw().equals(object));
        rebuildRaw();
    }

    /** Removes a single object term from whichever predicate-object holds it; drops the predicate-object if it empties. */
    void removeObjectTerm(Term object) {
        for (var i = 0; i < predicateObjects.size(); i++) {
            var predicateObject = predicateObjects.get(i);
            if (predicateObject.objects().contains(object)) {
                var remaining = predicateObject.objects().stream().filter(o -> !o.equals(object)).toList();
                if (remaining.isEmpty()) {
                    predicateObjects.remove(i);
                } else {
                    predicateObjects.set(i, new PredicateObject(predicateObject.predicate(), remaining));
                }
                rebuildRaw();
                return;
            }
        }
    }

    boolean isEmpty() {
        return predicateObjects.isEmpty();
    }

    /** Rebuilds the raw text canonically: "subject p1 o1 ; p2 o2 , o3 ." */
    private void rebuildRaw() {
        var text = new StringBuilder(subject.raw());
        var first = true;
        for (var predicateObject : predicateObjects) {
            text.append(first ? " " : " ; ").append(predicateObject.predicate().raw());
            first = false;
            text.append(' ').append(predicateObject.objects().getFirst().raw());
            for (var i = 1; i < predicateObject.objects().size(); i++) {
                text.append(" , ").append(predicateObject.objects().get(i).raw());
            }
        }
        text.append(" .");
        raw = text.toString();
    }
}
