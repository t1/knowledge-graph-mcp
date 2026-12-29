package dev.kg.turtle;

import org.apache.jena.rdf.model.Model;

import static org.apache.jena.vocabulary.RDF.type;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * A parsed Turtle file: an ordered list of {@link TurtleItem}s. Rendering concatenates
 * the raw texts, so comments, whitespace and ordering survive a parse/render
 * round-trip byte-identically. This is the public facade — parsing itself is
 * package-private ({@link TurtleParser}).
 */
public class TurtleDocument {

    private final List<TurtleItem> items = new ArrayList<>();

    TurtleDocument() {
    }

    /** Parses Turtle source into a document. */
    public static TurtleDocument parse(String text) {
        return new TurtleParser().parse(text);
    }

    /** Projects this document into a Jena model (the bridge used for SPARQL). */
    public Model toJenaModel() {
        return JenaModels.fromDocument(this);
    }

    void addTrivia(String text) {
        if (!text.isEmpty()) items.add(new Trivia(text));
    }

    void addDirective(Directive directive) {
        items.add(directive);
    }

    void addStatement(Statement statement) {
        items.add(statement);
    }

    public List<Directive> directives() {
        return items.stream().filter(Directive.class::isInstance).map(Directive.class::cast).toList();
    }

    public List<Statement> statements() {
        return items.stream().filter(Statement.class::isInstance).map(Statement.class::cast).toList();
    }

    public String prefixOf(String name) {
        for (var directive : directives()) {
            if (name.equals(directive.prefix())) {
                return directive.iri();
            }
        }
        return null;
    }

    public String render() {
        var text = new StringBuilder();
        for (var item : items) {
            text.append(switch (item) {
                case Trivia trivia -> trivia.text();
                case Directive directive -> directive.raw();
                case Statement statement -> statement.raw();
            });
        }
        return text.toString();
    }

    /** Appends a comment line at the end of the file. */
    public void addComment(String text) {
        items.add(new Trivia("# " + text + "\n"));
    }

    public void format() {
        format(List.of());
    }

    /**
     * Canonicalizes the document: directives stay on top in original order, statement
     * blocks (each with its leading comments) are sorted by subject, predicate-objects
     * within a statement are ordered ({@code a} first, then {@code predicateOrder},
     * then alphabetically). Whitespace inside statements is normalized; comments
     * between blocks are preserved.
     */
    public void format(List<String> predicateOrder) {
        record Block(List<String> comments, Statement statement) {
        }
        var header = new ArrayList<TurtleItem>();
        var blocks = new ArrayList<Block>();
        var pendingComments = new ArrayList<String>();
        var seenStatement = false;
        for (var item : items) {
            if (item instanceof Statement statement) {
                seenStatement = true;
                blocks.add(new Block(List.copyOf(pendingComments), statement));
                pendingComments.clear();
            } else if (item instanceof Trivia(String text)) {
                if (!seenStatement) {
                    header.add(item);
                } else {
                    // keep only comment lines; blank separator lines are normalized away
                    for (var line : text.split("\n")) {
                        if (!line.isBlank()) pendingComments.add(line + "\n");
                    }
                }
            } else {
                header.add(item);
            }
        }
        blocks.sort(Comparator.comparing(b -> b.statement().subject().raw()));
        items.clear();
        items.addAll(header);
        for (var block : blocks) {
            for (var comment : block.comments()) items.add(new Trivia(comment));
            block.statement().sortPredicateObjects(predicateOrder);
            items.add(block.statement());
            items.add(new Trivia("\n"));
        }
        for (var comment : pendingComments) items.add(new Trivia(comment));
    }

    /**
     * Adds a triple. If a statement for the subject exists, the predicate-object is
     * merged into its block via {@code ;}; otherwise a new statement block is appended.
     */
    public void addTriple(String subject, String predicate, String object) {
        for (var item : items) {
            if (item instanceof Statement statement && statement.subject().raw().equals(subject)) {
                statement.addPredicateObjectRaw(predicate, object);
                return;
            }
        }
        if (!items.isEmpty() && !(items.getLast() instanceof Trivia)) {
            items.add(new Trivia("\n"));
        }
        var raw = subject + " " + predicate + " " + object + " .";
        items.add(new Statement(new Term(subject),
                List.of(new PredicateObject(new Term(predicate), List.of(new Term(object)))), raw));
        items.add(new Trivia("\n"));
    }

    /** True if this document contains the given Jena triple (compared semantically, not by raw text). */
    public boolean containsJenaStatement(org.apache.jena.rdf.model.Statement target) {
        for (var statement : statements()) {
            for (var predicateObject : statement.predicateObjects()) {
                for (var o : predicateObject.objects()) {
                    if (JenaModels.sameResource(this, statement.subject(), target.getSubject())
                            && JenaModels.samePredicate(this, predicateObject.predicate(), target.getPredicate())
                            && JenaModels.sameNode(this, o, target.getObject())) return true;
                }
            }
        }
        return false;
    }

    /**
     * Adds a Jena triple, merging into the subject's block (matched by resolved IRI)
     * via {@code ;} if present, otherwise appending a new statement block. Terms are
     * rendered raw using this document's prefixes where possible.
     */
    public void addJenaStatement(org.apache.jena.rdf.model.Statement jenaStatement) {
        var predRaw = jenaStatement.getPredicate().equals(type)
                ? "a" : JenaModels.toRawIri(this, jenaStatement.getPredicate().getURI());
        var objRaw = JenaModels.toRawNode(this, jenaStatement.getObject());
        for (var item : items) {
            if (item instanceof Statement statement && JenaModels.sameResource(this, statement.subject(), jenaStatement.getSubject())) {
                statement.addPredicateObjectRaw(predRaw, objRaw);
                return;
            }
        }
        if (!items.isEmpty() && !(items.getLast() instanceof Trivia)) {
            items.add(new Trivia("\n"));
        }
        var subjRaw = JenaModels.toRawNode(this, jenaStatement.getSubject());
        var raw = subjRaw + " " + predRaw + " " + objRaw + " .";
        items.add(new Statement(new Term(subjRaw),
                List.of(new PredicateObject(new Term(predRaw), List.of(new Term(objRaw)))), raw));
        items.add(new Trivia("\n"));
    }

    /**
     * Removes a Jena triple, matched semantically (not by raw text). Removes just the
     * object if the predicate-object has more, drops the predicate-object if it empties,
     * and removes the whole statement block if it becomes empty.
     *
     * @return true if the triple was present
     */
    public boolean removeJenaStatement(org.apache.jena.rdf.model.Statement target) {
        for (var i = 0; i < items.size(); i++) {
            if (items.get(i) instanceof Statement statement
                    && JenaModels.sameResource(this, statement.subject(), target.getSubject())) {
                for (var predicateObject : statement.predicateObjects()) {
                    if (!JenaModels.samePredicate(this, predicateObject.predicate(), target.getPredicate())) continue;
                    for (var o : predicateObject.objects()) {
                        if (JenaModels.sameNode(this, o, target.getObject())) {
                            statement.removeObjectTerm(o);
                            if (statement.isEmpty()) {
                                items.remove(i);
                                if (i < items.size() && items.get(i) instanceof Trivia(String text) && text.isBlank()) {
                                    items.remove(i);
                                }
                            }
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * Removes a triple. Removes just the predicate-object if the block has more,
     * otherwise removes the whole statement block.
     *
     * @return true if the triple was present
     */
    public boolean removeTriple(String subject, String predicate, String object) {
        for (var i = 0; i < items.size(); i++) {
            if (items.get(i) instanceof Statement statement && statement.subject().raw().equals(subject)) {
                if (!statement.hasPredicateObject(predicate, object)) continue;
                if (statement.predicateObjects().size() == 1) {
                    items.remove(i);
                    if (i < items.size() && items.get(i) instanceof Trivia(String text) && text.isBlank()) {
                        items.remove(i);
                    }
                } else {
                    statement.removePredicateObject(predicate, object);
                }
                return true;
            }
        }
        return false;
    }
}
