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

    @Test void shouldResolveEmptyPrefixTerms() {
        var doc = TurtleDocument.parse("""
                @prefix : <https://ex/> .
                :s :p :o .
                """);

        var model = doc.toJenaModel();

        then(model.contains(
                model.createResource("https://ex/s"),
                model.createProperty("https://ex/p"),
                model.createResource("https://ex/o"))).isTrue();
    }

    @Test void shouldBeIsomorphicToJenaParseForEmptyPrefix() {
        var input = """
                @prefix : <https://ex/> .
                @prefix ddd: <https://ddd/> .

                :Shop a ddd:BoundedContext ;
                    :hasName "Corner Shop" ;
                    :hasOwner :Alice .
                """;
        var doc = TurtleDocument.parse(input);

        var ours = doc.toJenaModel();
        var jena = ModelFactory.createDefaultModel();
        jena.read(new StringReader(input), null, "TTL");

        then(ours.isIsomorphicWith(jena)).isTrue();
    }

    @Test void shouldAnswerSparqlAgainstEmptyPrefixFile() throws Exception {
        var text = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/test/resources/turtle/empty-prefix.ttl"));
        var model = TurtleDocument.parse(text).toJenaModel();

        var q = org.apache.jena.query.QueryExecutionFactory.create(
                "PREFIX : <https://shop.example.org/> SELECT ?name WHERE { :Shop :hasName ?name }",
                model);
        try (var qe = q) {
            var results = qe.execSelect();
            then(results.next().getLiteral("name").getString()).isEqualTo("Corner Shop");
            then(results.hasNext()).isFalse();
        }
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

    @Test void shouldMapLanguageTaggedLiteral() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p "hello"@en .
                """);

        var model = doc.toJenaModel();

        var stmt = model.listStatements().next();
        then(stmt.getObject().asLiteral().getString()).isEqualTo("hello");
        then(stmt.getObject().asLiteral().getLanguage()).isEqualTo("en");
    }

    @Test void shouldMapTypedLiteral() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
                ex:s ex:p "42"^^xsd:integer .
                """);

        var model = doc.toJenaModel();

        var stmt = model.listStatements().next();
        then(stmt.getObject().asLiteral().getDatatypeURI())
                .isEqualTo("http://www.w3.org/2001/XMLSchema#integer");
        then(stmt.getObject().asLiteral().getInt()).isEqualTo(42);
    }

    @Test void shouldMapEmptyBlankNodeSubjectToAnonResource() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                [] a ex:Thing .
                """);

        var model = doc.toJenaModel();

        var stmt = model.listStatements().next();
        then(stmt.getSubject().isAnon()).isTrue();
        then(stmt.getPredicate()).isEqualTo(RDF.type);
    }

    @Test void shouldMapBlankNodePropertyList() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p [ ex:q ex:r ] .
                """);

        var model = doc.toJenaModel();

        var stmt = model.listStatements(null, model.createProperty("https://ex/p"), (org.apache.jena.rdf.model.RDFNode) null).next();
        then(stmt.getObject().isAnon()).isTrue();
        then(model.contains(stmt.getObject().asResource(),
                model.createProperty("https://ex/q"),
                model.createResource("https://ex/r"))).isTrue();
    }

    @Test void shouldMapCollectionToRdfList() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p ( ex:a ex:b ex:c ) .
                """);

        var model = doc.toJenaModel();

        var head = model.listStatements(null, model.createProperty("https://ex/p"), (org.apache.jena.rdf.model.RDFNode) null)
                .next().getObject().asResource();
        var list = model.getList(head.asResource());
        then(list.size()).isEqualTo(3);
        then(list.get(0)).isEqualTo(model.createResource("https://ex/a"));
        then(list.get(1)).isEqualTo(model.createResource("https://ex/b"));
        then(list.get(2)).isEqualTo(model.createResource("https://ex/c"));
        then(model.listStatements(null, RDF.rest, RDF.nil).toList()).hasSize(1);
    }

    @Test void shouldMapEmptyCollectionToRdfNil() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p () .
                """);

        var model = doc.toJenaModel();

        var stmt = model.listStatements().next();
        then(stmt.getObject().asResource()).isEqualTo(RDF.nil);
    }

    @Test void shouldMapBooleanLiterals() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p true ; ex:q false .
                """);

        var model = doc.toJenaModel();

        then(model.size()).isEqualTo(2);
        var stmts = model.listStatements(null, model.createProperty("https://ex/p"), (org.apache.jena.rdf.model.RDFNode) null).toList();
        then(stmts.getFirst().getObject().asLiteral().getDatatypeURI())
                .isEqualTo("http://www.w3.org/2001/XMLSchema#boolean");
        then(stmts.getFirst().getObject().asLiteral().getBoolean()).isTrue();
        var jena = ModelFactory.createDefaultModel();
        jena.read(new StringReader("""
                @prefix ex: <https://ex/> .
                ex:s ex:p true ; ex:q false .
                """), null, "TTL");
        then(model.isIsomorphicWith(jena)).isTrue();
    }

    @Test void shouldMapNumericLiterals() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:i 42 ; ex:n -7 ; ex:d 3.14 ; ex:e 1e3 .
                """);

        var model = doc.toJenaModel();

        var jena = ModelFactory.createDefaultModel();
        jena.read(new StringReader("""
                @prefix ex: <https://ex/> .
                ex:s ex:i 42 ; ex:n -7 ; ex:d 3.14 ; ex:e 1e3 .
                """), null, "TTL");
        then(model.isIsomorphicWith(jena)).isTrue();
        then(model.listStatements(null, model.createProperty("https://ex/i"), (org.apache.jena.rdf.model.RDFNode) null)
                .next().getObject().asLiteral().getDatatypeURI())
                .isEqualTo("http://www.w3.org/2001/XMLSchema#integer");
        then(model.listStatements(null, model.createProperty("https://ex/d"), (org.apache.jena.rdf.model.RDFNode) null)
                .next().getObject().asLiteral().getDatatypeURI())
                .isEqualTo("http://www.w3.org/2001/XMLSchema#decimal");
        then(model.listStatements(null, model.createProperty("https://ex/e"), (org.apache.jena.rdf.model.RDFNode) null)
                .next().getObject().asLiteral().getDatatypeURI())
                .isEqualTo("http://www.w3.org/2001/XMLSchema#double");
    }

    @Test void shouldMatchBooleanLiteralJenaStatement() {
        var doc = TurtleDocument.parse("""
                @prefix ex: <https://ex/> .
                ex:s ex:p true .
                """);

        var model = doc.toJenaModel();
        var target = model.listStatements().next();

        then(doc.containsJenaStatement(target)).isTrue();
        then(doc.removeJenaStatement(target)).isTrue();
        then(doc.statements()).isEmpty();
    }

    @Test void shouldAnswerSparqlOverBooleanLiterals() {
        var doc = TurtleDocument.parse("""
                @prefix ddd: <https://ddd/> .
                ddd:Sales ddd:synchronous true .
                """);

        var q = org.apache.jena.query.QueryExecutionFactory.create(
                "PREFIX ddd: <https://ddd/> ASK { ?s ddd:synchronous true }",
                doc.toJenaModel());
        try (var qe = q) {
            then(qe.execAsk()).isTrue();
        }
    }

    @Test void shouldBeIsomorphicToJenaParseForExtendedSyntax() {
        var input = """
                @prefix ex: <https://ex/> .
                @prefix owl: <http://www.w3.org/2002/07/owl#> .
                @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .

                [] a owl:AllDisjointClasses ;
                   owl:members ( ex:A ex:B ) .

                ex:s ex:p "hello"@en , "42"^^xsd:integer , [ ex:q ex:r ] ;
                   ex:list ( ex:x ex:y ) .
                """;
        var doc = TurtleDocument.parse(input);

        var ours = doc.toJenaModel();
        var jena = ModelFactory.createDefaultModel();
        jena.read(new StringReader(input), null, "TTL");

        then(ours.isIsomorphicWith(jena)).isTrue();
    }
}
