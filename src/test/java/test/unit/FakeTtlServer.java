package test.unit;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Function;

/** Minimal fake remote server for URL-loading tests. Routes map a path to a {@link Served} response. */
class FakeTtlServer implements AutoCloseable {

    /** A canned response: either a body with a content type, or a redirect. */
    record Served(int status, String contentType, String body, String location) {
        static Served turtle(String body) {
            return new Served(200, "text/turtle", body, null);
        }

        static Served html(String body) {
            return new Served(200, "text/html", body, null);
        }

        static Served redirect(String location) {
            return new Served(303, null, null, location);
        }
    }

    /** What a route handler sees of the request: the server's base URL and the Accept header. */
    record Req(String base, String accept) {
    }

    private final HttpServer server;

    private FakeTtlServer(HttpServer server) {
        this.server = server;
    }

    static FakeTtlServer serving(String path, String ttl) {
        return servingRaw(Map.of(path, base -> Served.turtle(ttl)));
    }

    static FakeTtlServer serving(Map<String, Function<String, String>> routes) {
        Map<String, Function<String, Served>> raw = new java.util.HashMap<>();
        routes.forEach((path, fn) -> raw.put(path, base -> Served.turtle(fn.apply(base))));
        return servingRaw(raw);
    }

    static FakeTtlServer servingRaw(Map<String, Function<String, Served>> routes) {
        Map<String, Function<Req, Served>> withReq = new java.util.HashMap<>();
        routes.forEach((path, fn) -> withReq.put(path, req -> fn.apply(req.base())));
        return servingReq(withReq);
    }

    /** Routes decide based on the full request context (base URL + Accept header). */
    static FakeTtlServer servingReq(Map<String, Function<Req, Served>> routes) {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                var route = routes.get(exchange.getRequestURI().getPath());
                if (route == null) {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                    return;
                }
                var req = new Req("http://127.0.0.1:" + server.getAddress().getPort(),
                        exchange.getRequestHeaders().getFirst("Accept"));
                var served = route.apply(req);
                if (served.location() != null) {
                    exchange.getResponseHeaders().set("Location", served.location());
                    exchange.sendResponseHeaders(served.status(), -1);
                    exchange.close();
                    return;
                }
                var bytes = served.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", served.contentType());
                exchange.sendResponseHeaders(served.status(), bytes.length);
                try (var body = exchange.getResponseBody()) {
                    body.write(bytes);
                }
            });
            server.start();
            return new FakeTtlServer(server);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static FakeTtlServer notFound(String path) {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(path, exchange -> {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            });
            server.start();
            return new FakeTtlServer(server);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    @Override public void close() {
        server.stop(0);
    }
}
