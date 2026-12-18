package dev.kg.turtle;

import java.util.ArrayList;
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
        predicateObjects.sort(java.util.Comparator
                .comparingInt((PredicateObject po) -> rank(po.predicate().raw(), order))
                .thenComparing(po -> po.predicate().raw()));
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
        return predicateObjects.stream().anyMatch(po -> po.predicate().raw().equals(predicate)
                && po.objects().size() == 1 && po.objects().getFirst().raw().equals(object));
    }

    void removePredicateObject(String predicate, String object) {
        predicateObjects.removeIf(po -> po.predicate().raw().equals(predicate)
                && po.objects().size() == 1 && po.objects().getFirst().raw().equals(object));
        rebuildRaw();
    }

    /** Removes a single object term from whichever predicate-object holds it; drops the po if it empties. */
    void removeObjectTerm(Term object) {
        for (var i = 0; i < predicateObjects.size(); i++) {
            var po = predicateObjects.get(i);
            if (po.objects().contains(object)) {
                var remaining = po.objects().stream().filter(o -> !o.equals(object)).toList();
                if (remaining.isEmpty()) {
                    predicateObjects.remove(i);
                } else {
                    predicateObjects.set(i, new PredicateObject(po.predicate(), remaining));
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
        var sb = new StringBuilder(subject.raw());
        var first = true;
        for (var po : predicateObjects) {
            sb.append(first ? " " : " ; ").append(po.predicate().raw());
            first = false;
            sb.append(' ').append(po.objects().getFirst().raw());
            for (var i = 1; i < po.objects().size(); i++) {
                sb.append(" , ").append(po.objects().get(i).raw());
            }
        }
        sb.append(" .");
        raw = sb.toString();
    }
}
