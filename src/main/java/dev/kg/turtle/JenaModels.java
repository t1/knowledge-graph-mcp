package dev.kg.turtle;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;
import org.apache.jena.vocabulary.RDF;

/**
 * Projects a parsed {@link TurtleDocument} into a Jena {@link Model}. Jena never
 * parses file text — this mapper is the only way statements enter the model, which
 * keeps our rich tree the single source of truth. Package-private; reach it via
 * {@link TurtleDocument#toJenaModel()}.
 */
class JenaModels {

    public static Model fromDocument(TurtleDocument doc) {
        var model = ModelFactory.createDefaultModel();
        for (var statement : doc.statements()) {
            var subject = toResource(doc, statement.subject());
            for (var po : statement.predicateObjects()) {
                var predicate = toProperty(doc, po.predicate());
                for (var object : po.objects()) {
                    model.add(subject, predicate, toNode(doc, object));
                }
            }
        }
        return model;
    }

    private static Resource toResource(TurtleDocument doc, Term term) {
        return ResourceFactory.createResource(toIri(doc, term));
    }

    private static Property toProperty(TurtleDocument doc, Term term) {
        if (term.raw().equals("a")) return RDF.type;
        return ResourceFactory.createProperty(toIri(doc, term));
    }

    private static RDFNode toNode(TurtleDocument doc, Term term) {
        var raw = term.raw();
        if (raw.startsWith("\"")) {
            return ResourceFactory.createPlainLiteral(unescape(raw.substring(1, raw.length() - 1)));
        }
        return ResourceFactory.createResource(toIri(doc, term));
    }

    private static String unescape(String s) {
        var sb = new StringBuilder();
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                var next = s.charAt(++i);
                sb.append(switch (next) {
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case 'r' -> '\r';
                    case '"' -> '"';
                    case '\\' -> '\\';
                    default -> next;
                });
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Renders an IRI back to raw Turtle, compressing with a prefix the document declares. */
    static String toRawIri(TurtleDocument doc, String iri) {
        for (var d : doc.directives()) {
            if (iri.startsWith(d.iri())) {
                return d.prefix() + ":" + iri.substring(d.iri().length());
            }
        }
        return "<" + iri + ">";
    }

    /** Renders a Jena node as raw Turtle source valid in this document. */
    static String toRawNode(TurtleDocument doc, RDFNode node) {
        if (node.isLiteral()) return "\"" + escape(node.asLiteral().getLexicalForm()) + "\"";
        if (node.isURIResource()) return toRawIri(doc, node.asResource().getURI());
        return "_:" + node.asResource().getId().getLabelString();
    }

    private static String escape(String s) {
        var sb = new StringBuilder();
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            sb.append(switch (c) {
                case '\\' -> "\\\\";
                case '"' -> "\\\"";
                case '\n' -> "\\n";
                case '\t' -> "\\t";
                case '\r' -> "\\r";
                default -> String.valueOf(c);
            });
        }
        return sb.toString();
    }

    /** True if a parsed subject term resolves to the same resource as the Jena node. */
    static boolean sameResource(TurtleDocument doc, Term term, RDFNode node) {
        if (!node.isResource()) return false;
        var res = node.asResource();
        if (res.isAnon()) return term.raw().equals(toRawNode(doc, res));
        var raw = term.raw();
        if (raw.startsWith("<") && raw.endsWith(">")) return raw.substring(1, raw.length() - 1).equals(res.getURI());
        var colon = raw.indexOf(':');
        if (colon > 0) {
            var prefix = doc.prefixOf(raw.substring(0, colon));
            return prefix != null && (prefix + raw.substring(colon + 1)).equals(res.getURI());
        }
        return false;
    }

    /** True if a parsed predicate term is the same property as the Jena predicate. */
    static boolean samePredicate(TurtleDocument doc, Term term, Property property) {
        if (term.raw().equals("a")) return property.equals(RDF.type);
        return sameResource(doc, term, property);
    }

    /** True if a parsed object term resolves to the same Jena node. */
    static boolean sameNode(TurtleDocument doc, Term term, RDFNode node) {
        if (node.isLiteral()) return term.raw().startsWith("\"") && toNode(doc, term).equals(node);
        return sameResource(doc, term, node);
    }

    private static String toIri(TurtleDocument doc, Term term) {
        var raw = term.raw();
        if (raw.startsWith("<") && raw.endsWith(">")) {
            return raw.substring(1, raw.length() - 1);
        }
        var colon = raw.indexOf(':');
        if (colon > 0) {
            var prefix = doc.prefixOf(raw.substring(0, colon));
            if (prefix != null) {
                return prefix + raw.substring(colon + 1);
            }
        }
        throw new TurtleParseException("not an IRI term: " + raw);
    }
}
