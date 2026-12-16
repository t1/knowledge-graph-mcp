package test.unit;

import dev.kg.turtle.TurtleDocument;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.BDDAssertions.then;

class TurtleFormatTest {

    @Test void shouldSortStatementBlocksBySubject() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:b ex:p ex:o .
                # about a
                ex:a ex:q ex:u .
                """);

        doc.format();

        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                # about a
                ex:a ex:q ex:u .
                ex:b ex:p ex:o .
                """);
    }

    @Test void shouldSortPredicateObjectsWithinStatement() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:z ex:o1 ; ex:a ex:o2 .
                """);

        doc.format();

        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:s ex:a ex:o2 ; ex:z ex:o1 .
                """);
    }

    @Test void shouldKeepDirectivesOnTop() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                @prefix other: <https://other/> .
                ex:b ex:p ex:o .
                ex:a ex:q ex:u .
                """);

        doc.format();

        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                @prefix other: <https://other/> .
                ex:a ex:q ex:u .
                ex:b ex:p ex:o .
                """);
    }

    @Test void shouldAppendComment() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);

        doc.addComment("a note");

        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                # a note
                """);
    }

    @Test void shouldPutTypePredicateFirst() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o ; a ex:Class .
                """);

        doc.format();

        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:s a ex:Class ; ex:p ex:o .
                """);
    }

    @Test void shouldOrderPredicatesByGivenOrder() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:a ex:o1 ; ex:z ex:o2 ; ex:m ex:o3 .
                """);

        doc.format(List.of("ex:z", "ex:m"));

        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:s ex:z ex:o2 ; ex:m ex:o3 ; ex:a ex:o1 .
                """);
    }
}
