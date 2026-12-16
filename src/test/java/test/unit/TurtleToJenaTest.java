package test.unit;

import dev.kg.turtle.TurtleDocument;

import java.io.StringReader;

import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.BDDAssertions.then;

class TurtleToJenaTest {

    @Test void shouldMapIriTripleToStatement() {
        var doc = TurtleDocument.parse("<https://s> <https://p> <https://o> .\n");

        var model = doc.toJenaModel();

        then(model.size()).isEqualTo(1);
        then(model.contains(
                model.createResource("https://s"),
                model.createProperty("https://p"),
                model.createResource("https://o"))).isTrue();
    }

    @Test void shouldResolvePrefixedNames() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ex:o .
                """);

        var model = doc.toJenaModel();

        then(model.contains(
                model.createResource("https://ex/s"),
                model.createProperty("https://ex/p"),
                model.createResource("https://ex/o"))).isTrue();
    }

    @Test void shouldMapStringLiteralObject() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p "hello" .
                """);

        var model = doc.toJenaModel();

        then(model.size()).isEqualTo(1);
        var stmt = model.listStatements().next();
        then(stmt.getObject().isLiteral()).isTrue();
        then(stmt.getObject().asLiteral().getString()).isEqualTo("hello");
    }

    @Test void shouldBeIsomorphicToJenaParse() {
        var input = """
                # comment
                @prefix ex: <https://ex/> .

                ex:s ex:p ex:o , "lit" ; ex:q <https://x> .
                ex:t ex:p ex:u .
                """;
        var doc = TurtleDocument.parse(input);

        var ours = doc.toJenaModel();
        var jena = ModelFactory.createDefaultModel();
        jena.read(new StringReader(input), null, "TTL");

        then(ours.isIsomorphicWith(jena)).isTrue();
    }

    @Test void shouldMapKeywordAToRdfType() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s a ex:Thing .
                """);

        var model = doc.toJenaModel();

        then(model.listStatements().next().getPredicate()).isEqualTo(RDF.type);
    }
}
