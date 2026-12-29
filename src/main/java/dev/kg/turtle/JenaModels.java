package dev.kg.turtle;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.datatypes.xsd.XSDDatatype;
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
            var subject = toResource(model, doc, statement.subject());
            for (var predicateObject : statement.predicateObjects()) {
                var predicate = toProperty(doc, predicateObject.predicate());
                for (var object : predicateObject.objects()) {
                    model.add(subject, predicate, toNode(model, doc, object));
                }
            }
        }
        return model;
    }

    private static Resource toResource(Model model, TurtleDocument doc, Term term) {
        if (term.raw().startsWith("[")) return anonResource(model, doc, term);
        return ResourceFactory.createResource(toIri(doc, term));
    }

    /** A blank node term: a fresh anonymous resource, plus its inner predicate-objects if any. */
    private static Resource anonResource(Model model, TurtleDocument doc, Term term) {
        var bnode = model.createResource();
        var raw = term.raw();
        if (raw.length() > 2) { // "[ ... ]" with inner predicate-objects
            for (var predicateObject : TurtleParser.parsePredicateObjectList(raw.substring(1, raw.length() - 1))) {
                var predicate = toProperty(doc, predicateObject.predicate());
                for (var object : predicateObject.objects()) {
                    model.add(bnode, predicate, toNode(model, doc, object));
                }
            }
        }
        return bnode;
    }

    private static Property toProperty(TurtleDocument doc, Term term) {
        if (term.raw().equals("a")) return RDF.type;
        return ResourceFactory.createProperty(toIri(doc, term));
    }

    private static RDFNode toNode(Model model, TurtleDocument doc, Term term) {
        var raw = term.raw();
        if (raw.startsWith("\"") || raw.startsWith("'")) return toLiteral(model, doc, term);
        if (raw.startsWith("[")) return anonResource(model, doc, term);
        if (raw.startsWith("(")) return toList(model, doc, term);
        if (isBoolean(raw)) return model.createTypedLiteral(raw, XSDDatatype.XSDboolean.getURI());
        if (isNumber(raw)) return model.createTypedLiteral(raw, numberDatatype(raw).getURI());
        return ResourceFactory.createResource(toIri(doc, term));
    }

    /** True for a bare Turtle boolean literal term ({@code true} / {@code false}). */
    private static boolean isBoolean(String raw) {
        return raw.equals("true") || raw.equals("false");
    }

    /** True for a bare Turtle numeric literal term (integer, decimal or double). */
    private static boolean isNumber(String raw) {
        return raw.matches("[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?");
    }

    /** The XSD datatype a bare numeric literal term carries per the Turtle grammar. */
    private static XSDDatatype numberDatatype(String raw) {
        if (raw.indexOf('e') >= 0 || raw.indexOf('E') >= 0) return XSDDatatype.XSDdouble;
        if (raw.indexOf('.') >= 0) return XSDDatatype.XSDdecimal;
        return XSDDatatype.XSDinteger;
    }

    /** A collection term "( ... )" becomes an RDF list (RDF.nil when empty). */
    private static RDFNode toList(Model model, TurtleDocument doc, Term term) {
        var inner = term.raw().substring(1, term.raw().length() - 1);
        var items = TurtleParser.parseTermList(inner).stream()
                .map(t -> toNode(model, doc, t))
                .toList();
        if (items.isEmpty()) return RDF.nil;
        return model.createList(items.iterator());
    }

    /** Splits a raw literal into lexical form + suffix, then maps @lang / ^^datatype / plain. */
    private static RDFNode toLiteral(Model model, TurtleDocument doc, Term term) {
        var raw = term.raw();
        var quote = raw.charAt(0);
        var quoteLen = raw.startsWith("\"\"\"") || raw.startsWith("'''") ? 3 : 1;
        int end;
        if (quoteLen == 3) {
            end = raw.indexOf(String.valueOf(quote).repeat(3), quoteLen) + 3;
        } else {
            end = quoteLen;
            while (end < raw.length() && raw.charAt(end) != quote) {
                if (raw.charAt(end) == '\\') end++;
                end++;
            }
            end++; // closing quote
        }
        var lexical = unescape(raw.substring(quoteLen, end - quoteLen));
        var suffix = raw.substring(end);
        if (suffix.startsWith("@")) return ResourceFactory.createLangLiteral(lexical, suffix.substring(1));
        if (suffix.startsWith("^^")) {
            var datatype = suffix.substring(2);
            var dtUri = datatype.startsWith("<") && datatype.endsWith(">")
                    ? datatype.substring(1, datatype.length() - 1)
                    : toIri(doc, new Term(datatype));
            return model.createTypedLiteral(lexical, dtUri);
        }
        return ResourceFactory.createPlainLiteral(lexical);
    }

    private static String unescape(String s) {
        var text = new StringBuilder();
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                var next = s.charAt(++i);
                text.append(switch (next) {
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case 'r' -> '\r';
                    case '"' -> '"';
                    case '\\' -> '\\';
                    default -> next;
                });
            } else {
                text.append(c);
            }
        }
        return text.toString();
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
        if (node.isLiteral()) {
            var lit = node.asLiteral();
            var lex = "\"" + escape(lit.getLexicalForm()) + "\"";
            if (lit.getLanguage() != null && !lit.getLanguage().isEmpty()) return lex + "@" + lit.getLanguage();
            var datatype = lit.getDatatypeURI();
            if (datatype != null && !datatype.equals("http://www.w3.org/2001/XMLSchema#string")) {
                return lex + "^^" + toRawIri(doc, datatype);
            }
            return lex;
        }
        if (node.isURIResource()) return toRawIri(doc, node.asResource().getURI());
        return "_:" + node.asResource().getId().getLabelString();
    }

    private static String escape(String s) {
        var text = new StringBuilder();
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            text.append(switch (c) {
                case '\\' -> "\\\\";
                case '"' -> "\\\"";
                case '\n' -> "\\n";
                case '\t' -> "\\t";
                case '\r' -> "\\r";
                default -> String.valueOf(c);
            });
        }
        return text.toString();
    }

    /** True if a parsed subject term resolves to the same resource as the Jena node. */
    static boolean sameResource(TurtleDocument doc, Term term, RDFNode node) {
        if (!node.isResource()) return false;
        var res = node.asResource();
        if (res.isAnon()) return term.raw().equals(toRawNode(doc, res));
        var raw = term.raw();
        if (raw.startsWith("<") && raw.endsWith(">")) return raw.substring(1, raw.length() - 1).equals(res.getURI());
        var colon = raw.indexOf(':');
        if (colon >= 0) { // colon == 0 is the empty prefix (":localName")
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
        var raw = term.raw();
        if (node.isLiteral()) {
            if (!raw.startsWith("\"") && !raw.startsWith("'") && !isBoolean(raw) && !isNumber(raw)) return false;
            return toNode(ModelFactory.createDefaultModel(), doc, term).equals(node);
        }
        return sameResource(doc, term, node);
    }

    private static String toIri(TurtleDocument doc, Term term) {
        var raw = term.raw();
        if (raw.startsWith("<") && raw.endsWith(">")) {
            return raw.substring(1, raw.length() - 1);
        }
        var colon = raw.indexOf(':');
        if (colon >= 0) { // colon == 0 is the empty prefix (":localName")
            var prefix = doc.prefixOf(raw.substring(0, colon));
            if (prefix != null) {
                return prefix + raw.substring(colon + 1);
            }
        }
        throw new TurtleParseException("not an IRI term: " + raw);
    }
}
