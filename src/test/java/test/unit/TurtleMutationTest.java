package test.unit;

import dev.kg.turtle.TurtleDocument;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.BDDAssertions.then;

class TurtleMutationTest {

    @Test void shouldAppendNewStatementWhenSubjectNotPresent() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);

        doc.addTriple("ex:t", "ex:q", "ex:u");

        then(doc.statements()).hasSize(2);
        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                ex:t ex:q ex:u .
                """);
    }

    @Test void shouldMergeIntoExistingSubjectBlock() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p1 ex:o1 .
                """);

        doc.addTriple("ex:s", "ex:p2", "ex:o2");

        then(doc.statements()).hasSize(1);
        then(doc.statements().getFirst().predicateObjects()).hasSize(2);
        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:s ex:p1 ex:o1 ; ex:p2 ex:o2 .
                """);
    }

    @Test void shouldRemovePredicateObjectKeepingBlock() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p1 ex:o1 ; ex:p2 ex:o2 .
                """);

        var removed = doc.removeTriple("ex:s", "ex:p2", "ex:o2");

        then(removed).isTrue();
        then(doc.statements().getFirst().predicateObjects()).hasSize(1);
        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:s ex:p1 ex:o1 .
                """);
    }

    @Test void shouldRemoveWholeBlockWhenLastPredicateObjectRemoved() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                ex:t ex:q ex:u .
                """);

        var removed = doc.removeTriple("ex:s", "ex:p", "ex:o");

        then(removed).isTrue();
        then(doc.statements()).hasSize(1);
        then(doc.render()).isEqualTo("""
                @prefix ex: <https://ex/> .
                ex:t ex:q ex:u .
                """);
    }

    @Test void shouldPreserveCommentsAroundMutations() {
        var doc = TurtleDocument.parse("""
                # file header
                @prefix ex: <https://ex/> .

                # about s
                ex:s ex:p ex:o .
                """);

        doc.addTriple("ex:t", "ex:q", "ex:u");

        then(doc.render()).contains("# file header").contains("# about s");
    }

    @Test void shouldReflectMutationInJenaModel() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);

        doc.addTriple("ex:s", "ex:q", "ex:u");
        var model = doc.toJenaModel();

        then(model.size()).isEqualTo(2);
        then(model.contains(
                model.createResource("https://ex/s"),
                model.createProperty("https://ex/q"),
                model.createResource("https://ex/u"))).isTrue();
    }
}
