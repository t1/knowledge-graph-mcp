package test.unit;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/** Minimal fake remote server serving Turtle content, for URL-loading tests. */
class FakeTtlServer implements AutoCloseable {

    private final HttpServer server;

    private FakeTtlServer(HttpServer server) {
        this.server = server;
    }

    static FakeTtlServer serving(String path, String ttl) {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(path, exchange -> {
                var bytes = ttl.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/turtle");
                exchange.sendResponseHeaders(200, bytes.length);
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
