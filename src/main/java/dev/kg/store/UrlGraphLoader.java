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
import java.util.regex.Pattern;

/**
 * Fetches Turtle documents from remote http(s) URLs. Sends an {@code Accept: text/turtle}
 * header (servers that support content negotiation redirect to the actual file). If the
 * response is an HTML landing page instead, its Turtle links are followed:
 * {@code <link rel="alternate" type="text/turtle">} first, otherwise {@code <a href="*.ttl">}.
 * {@code owl:imports} in fetched documents are followed recursively as well. Cycle-safe via
 * a visited set, capped by {@code maxFiles}; single responses larger than {@code maxBytes}
 * are rejected (checked against Content-Length when present and enforced while streaming).
 */
public class UrlGraphLoader {

    /** Default upper bound on resources fetched for one URL (files, imports, HTML links). */
    public static final int DEFAULT_MAX_FILES = 100;

    /** Default upper bound on the size of a single fetched response. */
    public static final long DEFAULT_MAX_FILE_BYTES = 10L * 1024 * 1024;

    private static final String ACCEPT = "text/turtle, application/n-triples;q=0.9, application/rdf+xml;q=0.8, text/html;q=0.1";

    private static final Pattern LINK_TAG = Pattern.compile("<link\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANCHOR_TAG = Pattern.compile("<a\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern HREF_ATTR = Pattern.compile("href\\s*=\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern TYPE_ATTR = Pattern.compile("type\\s*=\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern REL_ATTR = Pattern.compile("rel\\s*=\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern RDF_FILE = Pattern.compile("\\.(ttl|n3|trig)(\\?.*)?$", Pattern.CASE_INSENSITIVE);

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** Fetches with the default limits ({@link #DEFAULT_MAX_FILES}, {@link #DEFAULT_MAX_FILE_BYTES}). */
    public List<RemoteFile> fetch(String url) {
        return fetch(url, DEFAULT_MAX_FILES, DEFAULT_MAX_FILE_BYTES);
    }

    /**
     * Fetches the document(s) at {@code url}: the Turtle file itself, or the Turtle links of
     * an HTML landing page, plus everything transitively {@code owl:imports}ed, in fetch order.
     */
    public List<RemoteFile> fetch(String url, int maxFiles, long maxBytes) {
        var visited = new LinkedHashSet<String>();
        var result = new ArrayList<RemoteFile>();
        fetchInto(URI.create(url), visited, result, maxFiles, maxBytes);
        return result;
    }

    private void fetchInto(URI uri, Set<String> visited, List<RemoteFile> out, int maxFiles, long maxBytes) {
        if (visited.size() >= maxFiles) {
            throw new RemoteFetchException("more than " + maxFiles + " remote resources fetched (files, owl:imports, HTML links) starting from " + uri);
        }
        if (!visited.add(uri.toString())) return; // already fetched (also breaks cycles)
        var fetched = get(uri, maxBytes);
        var document = tryParse(fetched.body(), uri);
        if (document == null) {
            // not Turtle: an HTML landing page — follow its Turtle links instead
            var links = turtleLinks(fetched.body());
            if (links.isEmpty()) {
                throw new RemoteFetchException("no Turtle found at " + uri
                        + " (HTML page without Turtle links, content-type " + fetched.contentType() + ")");
            }
            for (var link : links) {
                fetchInto(fetched.uri().resolve(link), visited, out, maxFiles, maxBytes);
            }
            return;
        }
        out.add(new RemoteFile(uri, document));
        for (var importIri : owlImportsOf(document)) {
            fetchInto(fetched.uri().resolve(importIri), visited, out, maxFiles, maxBytes);
        }
    }

    /** A fetched response: final (post-redirect) URI, content type, and capped body. */
    private record Fetched(URI uri, String contentType, String body) {
    }

    private Fetched get(URI uri, long maxBytes) {
        var request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("Accept", ACCEPT)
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
            return new Fetched(response.uri(), response.headers().firstValue("Content-Type").orElse(""), body);
        } catch (IOException e) {
            throw new RemoteFetchException("cannot fetch " + uri + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RemoteFetchException("interrupted while fetching " + uri, e);
        }
    }

    /** Parses the body as Turtle; null if it is not Turtle (e.g. an HTML page). */
    private static TurtleDocument tryParse(String body, URI uri) {
        try {
            return TurtleDocument.parse(body);
        } catch (TurtleParseException e) {
            if (isHtml(body)) return null;
            throw new RemoteFetchException("invalid Turtle from " + uri + ": " + e.getMessage(), e);
        }
    }

    private static boolean isHtml(String body) {
        var trimmed = body.stripLeading().toLowerCase();
        return trimmed.startsWith("<!doctype html") || trimmed.startsWith("<html");
    }

    /**
     * Turtle links of an HTML page: {@code <link rel="alternate" type="text/turtle" href>}
     * entries if present, otherwise all {@code <a href="*.ttl|n3|trig">} anchors, deduplicated
     * in document order.
     */
    private static List<String> turtleLinks(String html) {
        var links = new LinkedHashSet<String>();
        LINK_TAG.matcher(html).results().forEach(m -> {
            var tag = m.group();
            var rel = attr(REL_ATTR, tag);
            var type = attr(TYPE_ATTR, tag);
            var href = attr(HREF_ATTR, tag);
            if (href != null && rel != null && rel.toLowerCase().contains("alternate")
                    && type != null && type.toLowerCase().contains("turtle")) {
                links.add(href);
            }
        });
        if (!links.isEmpty()) return List.copyOf(links);
        ANCHOR_TAG.matcher(html).results().forEach(m -> {
            var href = attr(HREF_ATTR, m.group());
            if (href != null && RDF_FILE.matcher(href).find()) links.add(href);
        });
        return List.copyOf(links);
    }

    private static String attr(Pattern pattern, String tag) {
        var m = pattern.matcher(tag);
        return m.find() ? m.group(1) : null;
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
