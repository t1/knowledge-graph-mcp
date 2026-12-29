package dev.kg.store;

import dev.kg.turtle.TurtleDocument;
import dev.kg.turtle.TurtleParseException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Fetches a Turtle document from a remote http(s) URL. */
public class UrlGraphLoader {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public RemoteFile fetch(String url) {
        var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new RemoteFetchException("HTTP " + response.statusCode() + " for " + url);
            }
            return new RemoteFile(URI.create(url), TurtleDocument.parse(response.body()));
        } catch (TurtleParseException e) {
            throw new RemoteFetchException("invalid Turtle from " + url + ": " + e.getMessage(), e);
        } catch (IOException e) {
            throw new RemoteFetchException("cannot fetch " + url + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RemoteFetchException("interrupted while fetching " + url, e);
        }
    }
}
