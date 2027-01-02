package dev.kg.store;

import dev.kg.turtle.TurtleDocument;
import dev.kg.turtle.TurtleParseException;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.vocabulary.OWL;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Fetches Turtle documents from remote http(s) URLs, following {@code owl:imports}
 * recursively (cycle-safe via a visited set, capped by {@code maxFiles}) and rejecting
 * single files larger than {@code maxBytes} (checked against Content-Length when present
 * and enforced while streaming the body).
 */
public class UrlGraphLoader {

    /** Default upper bound on files fetched for one URL, including transitive owl:imports. */
    public static final int DEFAULT_MAX_FILES = 100;

    /** Default upper bound on the size of a single fetched Turtle file. */
    public static final long DEFAULT_MAX_FILE_BYTES = 10L * 1024 * 1024;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** Fetches with the default limits ({@link #DEFAULT_MAX_FILES}, {@link #DEFAULT_MAX_FILE_BYTES}). */
    public List<RemoteFile> fetch(String url) {
        return fetch(url, DEFAULT_MAX_FILES, DEFAULT_MAX_FILE_BYTES);
    }

    /**
     * Fetches the document at {@code url} plus everything it transitively
     * {@code owl:imports}, in fetch order (the requested file first).
     */
    public List<RemoteFile> fetch(String url, int maxFiles, long maxBytes) {
        var visited = new LinkedHashSet<String>();
        var result = new ArrayList<RemoteFile>();
        fetchInto(URI.create(url), visited, result, maxFiles, maxBytes);
        return result;
    }

    private void fetchInto(URI uri, Set<String> visited, List<RemoteFile> out, int maxFiles, long maxBytes) {
        if (!visited.add(uri.toString())) return; // already fetched (also breaks import cycles)
        if (out.size() >= maxFiles) {
            throw new RemoteFetchException("more than " + maxFiles + " files via owl:imports starting from " + uri);
        }
        var remote = fetchOne(uri, maxBytes);
        out.add(remote);
        for (var importIri : owlImportsOf(remote.document())) {
            fetchInto(uri.resolve(importIri), visited, out, maxFiles, maxBytes);
        }
    }

    private RemoteFile fetchOne(URI uri, long maxBytes) {
        var request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                response.body().close();
                throw new RemoteFetchException("HTTP " + response.statusCode() + " for " + uri);
            }
            var contentLength = response.headers().firstValueAsLong("Content-Length");
            if (contentLength.isPresent() && contentLength.getAsLong() > maxBytes) {
                response.body().close();
                throw new RemoteFetchException("remote file larger than " + maxBytes + " bytes: " + uri);
            }
            String body;
            try (var in = response.body()) {
                body = readUpTo(in, maxBytes, uri);
            }
            return new RemoteFile(uri, TurtleDocument.parse(body));
        } catch (TurtleParseException e) {
            throw new RemoteFetchException("invalid Turtle from " + uri + ": " + e.getMessage(), e);
        } catch (IOException e) {
            throw new RemoteFetchException("cannot fetch " + uri + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RemoteFetchException("interrupted while fetching " + uri, e);
        }
    }

    /** Reads the stream to EOF, failing as soon as more than {@code maxBytes} arrive. */
    private static String readUpTo(InputStream in, long maxBytes, URI uri) throws IOException {
        var out = new ByteArrayOutputStream();
        var chunk = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(chunk)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new RemoteFetchException("remote file larger than " + maxBytes + " bytes: " + uri);
            }
            out.write(chunk, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /** IRIs of this document's {@code owl:imports} objects, resolved via the document's prefixes. */
    private static List<String> owlImportsOf(TurtleDocument document) {
        var imports = new ArrayList<String>();
        for (var st : document.toJenaModel().listStatements(null, OWL.imports, (RDFNode) null).toList()) {
            if (st.getObject().isURIResource()) {
                imports.add(st.getObject().asResource().getURI());
            }
        }
        return imports;
    }
}
