package test.unit;

import dev.kg.turtle.TurtleDocument;
import dev.kg.turtle.TurtleParseException;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.BDDAssertions.then;
import static org.assertj.core.api.BDDAssertions.thenThrownBy;

class TurtleParserTest {

    @Test void shouldParseEmptyDocument() {
        var doc = TurtleDocument.parse("");

        then(doc.directives()).isEmpty();
        then(doc.statements()).isEmpty();
        then(doc.render()).isEmpty();
    }

    @Test void shouldParsePrefixDirective() {
        var doc = TurtleDocument.parse("@prefix ex: <https://example.org/> .\n");

        then(doc.prefixOf("ex")).isEqualTo("https://example.org/");
        then(doc.render()).isEqualTo("@prefix ex: <https://example.org/> .\n");
    }

    @Test void shouldParseEmptyPrefixDirective() {
        var input = "@prefix : <https://example.org/> .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.prefixOf("")).isEqualTo("https://example.org/");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseEmptyPrefixTerms() {
        var input = "@prefix : <https://ex/> .\n:s :p :o .\n";
        var doc = TurtleDocument.parse(input);

        var st = doc.statements().getFirst();
        then(st.subject().raw()).isEqualTo(":s");
        then(st.predicateObjects().getFirst().predicate().raw()).isEqualTo(":p");
        then(st.predicateObjects().getFirst().objects().getFirst().raw()).isEqualTo(":o");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseEmptyPrefixTermFollowedDirectlyByDot() {
        var input = ":s :p :o.\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements()).hasSize(1);
        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw()).isEqualTo(":o");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseSimpleTripleStatement() {
        var doc = TurtleDocument.parse("<https://s> <https://p> <https://o> .\n");

        then(doc.statements()).hasSize(1);
        then(doc.statements().getFirst().subject().raw()).isEqualTo("<https://s>");
        then(doc.render()).isEqualTo("<https://s> <https://p> <https://o> .\n");
    }

    @Test void shouldPreserveCommentsAndWhitespaceOnRoundTrip() {
        var input = """
                # a comment
                @prefix ex: <https://ex/> .

                # about the subject
                ex:s ex:p ex:o . # trailing
                """;

        var doc = TurtleDocument.parse(input);

        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseSemicolonPredicateObjectList() {
        var doc = TurtleDocument.parse("ex:s ex:p1 ex:o1 ; ex:p2 ex:o2 .\n");

        then(doc.statements()).hasSize(1);
        then(doc.statements().getFirst().predicateObjects()).hasSize(2);
    }

    @Test void shouldParseCommaObjectList() {
        var doc = TurtleDocument.parse("ex:s ex:p ex:o1 , ex:o2 .\n");

        then(doc.statements().getFirst().predicateObjects()).hasSize(1);
        then(doc.statements().getFirst().predicateObjects().getFirst().objects()).hasSize(2);
    }

    @Test void shouldParseStringLiteralObject() {
        var doc = TurtleDocument.parse("ex:s ex:p \"hello\" .\n");

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw()).isEqualTo("\"hello\"");
    }

    @Test void shouldRejectInvalidTurtle() {
        var input = "ex:s ex:p .\n"; // missing object

        thenThrownBy(() -> TurtleDocument.parse(input))
                .isInstanceOf(TurtleParseException.class);
    }

    @Test void shouldParseLanguageTaggedLiteral() {
        var input = "ex:s ex:p \"hello\"@en .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw())
                .isEqualTo("\"hello\"@en");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseLanguageTagWithRegionSubtag() {
        var input = "ex:s ex:p \"hello\"@en-US .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw())
                .isEqualTo("\"hello\"@en-US");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseTypedLiteralWithPrefixedDatatype() {
        var input = "@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\nex:s ex:p \"42\"^^xsd:integer .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw())
                .isEqualTo("\"42\"^^xsd:integer");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseTypedLiteralWithIriDatatype() {
        var input = "ex:s ex:p \"42\"^^<http://www.w3.org/2001/XMLSchema#integer> .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw())
                .isEqualTo("\"42\"^^<http://www.w3.org/2001/XMLSchema#integer>");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseEmptyBlankNodeSubject() {
        var input = "[] a ex:Thing .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().subject().raw()).isEqualTo("[]");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseBlankNodePropertyListAsObject() {
        var input = "ex:s ex:p [ ex:q ex:r ] .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw())
                .isEqualTo("[ ex:q ex:r ]");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseBlankNodePropertyListAsSubject() {
        var input = "[ ex:p ex:o ] ex:q ex:r .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().subject().raw()).isEqualTo("[ ex:p ex:o ]");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseCollectionObject() {
        var input = "ex:s ex:p ( ex:a ex:b ex:c ) .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw())
                .isEqualTo("( ex:a ex:b ex:c )");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseEmptyCollection() {
        var input = "ex:s ex:p () .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw())
                .isEqualTo("()");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseTripleQuotedString() {
        var input = "ex:s ex:p \"\"\"multi\nline\"\"\" .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw())
                .isEqualTo("\"\"\"multi\nline\"\"\"");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldParseSingleQuotedString() {
        var input = "ex:s ex:p 'it\\'s' .\n";
        var doc = TurtleDocument.parse(input);

        then(doc.statements().getFirst().predicateObjects().getFirst().objects().getFirst().raw())
                .isEqualTo("'it\\'s'");
        then(doc.render()).isEqualTo(input);
    }

    @Test void shouldRejectUnterminatedCollection() {
        var input = "ex:s ex:p ( ex:a ex:b .\n";

        thenThrownBy(() -> TurtleDocument.parse(input))
                .isInstanceOf(TurtleParseException.class);
    }
}
