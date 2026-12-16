package io.github.returnaction.fitness.gateway;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

final class TestUpstream implements AutoCloseable {

    final AtomicInteger calls = new AtomicInteger();
    final AtomicInteger status = new AtomicInteger(200);
    final AtomicReference<Received> received = new AtomicReference<>();
    final AtomicReference<String> responseBody = new AtomicReference<>("{\"result\":\"unchanged\"}");
    private final HttpServer server;

    TestUpstream() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                calls.incrementAndGet();
                var headers = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
                exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, List.copyOf(values)));
                byte[] body = exchange.getRequestBody().readAllBytes();
                received.set(new Received(exchange.getRequestMethod(), exchange.getRequestURI().toString(), headers,
                        body));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                String path = exchange.getRequestURI().getPath();
                // Проверяем, что Gateway сам задаёт no-store для успешных ответов Video Proof и Moderation.
                boolean omitCacheControl = path.equals("/api/v1/exercise-catalog")
                        || path.startsWith("/api/v1/video-proof/") || path.startsWith("/api/v1/moderation/");
                if (status.get() != 200 || !omitCacheControl) {
                    exchange.getResponseHeaders().set("Cache-Control", "no-store");
                }
                exchange.getResponseHeaders().set("X-Request-Id", "upstream-id");
                exchange.getResponseHeaders().set("Set-Cookie", "upstream=private");
                exchange.getResponseHeaders().set("Location", baseUrl() + "/redirect-target");
                if (status.get() == 429) {
                    exchange.getResponseHeaders().set("Retry-After", "17");
                }
                if (status.get() == 401) {
                    exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                }
                byte[] response = responseBody.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status.get(), response.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(response);
                }
            });
            server.start();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    record Received(String method,
                    String path,
                    Map<String, List<String>> headers,
                    byte[] bytes) {

        /** Декодирует тело только для проверок текстовых значений. */
        String body() {
            return new String(bytes, StandardCharsets.UTF_8);
        }

        String header(String name) {
            var values = headers.get(name);
            return values == null ? null : values.getFirst();
        }
    }
}
