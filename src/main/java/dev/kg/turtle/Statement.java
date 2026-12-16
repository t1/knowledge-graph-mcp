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
