package dev.kg.turtle;

import java.util.ArrayList;
import java.util.List;

/**
 * Tokenizer + recursive-descent parser for Turtle. Produces a {@link TurtleDocument}
 * of raw-text items, so a parsed document renders back byte-identically.
 * Package-private: use {@link TurtleDocument#parse(String)}.
 */
class TurtleParser {

    enum Kind { WS, COMMENT, AT, IRI, PNAME, STRING, NUMBER, WORD, PUNCT, EOF }

    record Token(Kind kind, String raw, int offset) {
    }

    TurtleDocument parse(String text) {
        return new Parser(text, tokenize(text)).parseDocument();
    }

    private static List<Token> tokenize(String text) {
        var tokens = new ArrayList<Token>();
        var i = 0;
        var n = text.length();
        while (i < n) {
            var c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                var start = i;
                while (i < n && Character.isWhitespace(text.charAt(i))) i++;
                tokens.add(new Token(Kind.WS, text.substring(start, i), start));
            } else if (c == '#') {
                var start = i;
                while (i < n && text.charAt(i) != '\n') i++;
                tokens.add(new Token(Kind.COMMENT, text.substring(start, i), start));
            } else if (c == '<') {
                var start = i;
                i++;
                while (i < n && text.charAt(i) != '>') i++;
                if (i >= n) throw new TurtleParseException("unterminated IRI at " + start);
                i++;
                tokens.add(new Token(Kind.IRI, text.substring(start, i), start));
            } else if (c == '"') {
                var start = i;
                i++;
                while (i < n && text.charAt(i) != '"') {
                    if (text.charAt(i) == '\\') i++;
                    i++;
                }
                if (i >= n) throw new TurtleParseException("unterminated string at " + start);
                i++;
                tokens.add(new Token(Kind.STRING, text.substring(start, i), start));
            } else if (c == '@') {
                var start = i;
                i++;
                while (i < n && Character.isLetter(text.charAt(i))) i++;
                tokens.add(new Token(Kind.AT, text.substring(start, i), start));
            } else if (c == '.' || c == ';' || c == ',' || c == '(' || c == ')' || c == '[' || c == ']') {
                tokens.add(new Token(Kind.PUNCT, text.substring(i, i + 1), i));
                i++;
            } else if (c == '^' && i + 1 < n && text.charAt(i + 1) == '^') {
                tokens.add(new Token(Kind.PUNCT, "^^", i));
                i += 2;
            } else if (Character.isLetter(c) || c == '_' || Character.isDigit(c) || c == '-' || c == '+') {
                var start = i;
                while (i < n && isWordChar(text.charAt(i))) i++;
                var raw = text.substring(start, i);
                var kind = raw.indexOf(':') >= 0 ? Kind.PNAME
                        : Character.isDigit(c) || c == '-' || c == '+' ? Kind.NUMBER : Kind.WORD;
                tokens.add(new Token(kind, raw, start));
            } else {
                throw new TurtleParseException("unexpected character '" + c + "' at " + i);
            }
        }
        tokens.add(new Token(Kind.EOF, "", n));
        return tokens;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.' || c == ':';
    }

    private static final class Parser {
        private final String source;
        private final List<Token> tokens;
        private final TurtleDocument doc = new TurtleDocument();
        private int pos;
        private int lastEnd;

        Parser(String source, List<Token> tokens) {
            this.source = source;
            this.tokens = tokens;
        }

        TurtleDocument parseDocument() {
            while (true) {
                var triviaStart = peek().offset();
                while (peek().kind() == Kind.WS || peek().kind() == Kind.COMMENT) pos++;
                doc.addTrivia(source.substring(triviaStart, peek().offset()));
                if (peek().kind() == Kind.EOF) break;
                if (peek().kind() == Kind.AT) {
                    parseDirective();
                } else {
                    parseTriples();
                }
            }
            return doc;
        }

        private void parseDirective() {
            var start = peek().offset();
            var keyword = nextSignificant().raw();
            if (keyword.equals("@prefix")) {
                var name = nextSignificant();
                if (name.kind() != Kind.PNAME) throw error("expected prefix name after @prefix");
                var iri = nextSignificant();
                if (iri.kind() != Kind.IRI) throw error("expected IRI after prefix name");
                expectDot();
                var raw = source.substring(start, lastEnd);
                var prefix = name.raw().substring(0, name.raw().length() - 1);
                doc.addDirective(new Directive(raw, prefix, iri.raw().substring(1, iri.raw().length() - 1)));
            } else if (keyword.equals("@base")) {
                var iri = nextSignificant();
                if (iri.kind() != Kind.IRI) throw error("expected IRI after @base");
                expectDot();
                doc.addDirective(new Directive(source.substring(start, lastEnd), null, null));
            } else {
                throw error("unknown directive " + keyword);
            }
        }

        private void parseTriples() {
            var start = peek().offset();
            var subject = parseTerm();
            var pos = new ArrayList<PredicateObject>();
            pos.add(parsePredicateObject());
            while (peekSignificantIs(";")) {
                nextSignificant();
                if (peekSignificantIs(".")) break;
                pos.add(parsePredicateObject());
            }
            expectDot();
            doc.addStatement(new Statement(subject, List.copyOf(pos), source.substring(start, lastEnd)));
        }

        private PredicateObject parsePredicateObject() {
            var predicate = parseVerb();
            var objects = new ArrayList<Term>();
            objects.add(parseTerm());
            while (peekSignificantIs(",")) {
                nextSignificant();
                objects.add(parseTerm());
            }
            return new PredicateObject(predicate, List.copyOf(objects));
        }

        private Term parseVerb() {
            var t = nextSignificant();
            if (t.kind() == Kind.WORD && t.raw().equals("a")) return new Term(t.raw());
            if (t.kind() != Kind.IRI && t.kind() != Kind.PNAME) throw error("expected predicate, got " + t.raw());
            return new Term(t.raw());
        }

        private Term parseTerm() {
            var t = nextSignificant();
            return switch (t.kind()) {
                case IRI, PNAME, STRING, NUMBER, WORD -> new Term(t.raw());
                default -> throw error("expected term, got '" + t.raw() + "'");
            };
        }

        private Token peek() {
            return tokens.get(pos);
        }

        private Token nextSignificant() {
            while (peek().kind() == Kind.WS || peek().kind() == Kind.COMMENT) pos++;
            var t = tokens.get(pos);
            pos++;
            lastEnd = t.offset() + t.raw().length();
            return t;
        }

        private boolean peekSignificantIs(String punct) {
            var i = pos;
            while (tokens.get(i).kind() == Kind.WS || tokens.get(i).kind() == Kind.COMMENT) i++;
            return tokens.get(i).kind() == Kind.PUNCT && tokens.get(i).raw().equals(punct);
        }

        private void expectDot() {
            var t = nextSignificant();
            if (t.kind() != Kind.PUNCT || !t.raw().equals(".")) {
                throw error("expected '.', got '" + t.raw() + "'");
            }
        }

        private TurtleParseException error(String message) {
            return new TurtleParseException(message + " (near offset " + peek().offset() + ")");
        }
    }
}
