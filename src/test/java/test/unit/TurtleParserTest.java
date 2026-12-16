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
}
