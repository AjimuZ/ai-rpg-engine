package org.rpgengine.inference.hosted;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loopback HTTP double of the gateway in front of a hosted text API. Every reply is scripted by the test: this is a
 * fixture and not a provider, and it shows nothing about how a real one answers. It reports both text destinations with a
 * loaded key until told otherwise, records each task request, and answers an unscripted one with a provider error.
 */
final class ScriptedGateway implements AutoCloseable {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** One task request as received. */
    record Seen(String target, JsonNode body) {
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Queue<Consumer<HttpExchange>> script = new ConcurrentLinkedQueue<>();
    private final List<Seen> tasks = Collections.synchronizedList(new ArrayList<>());
    private final List<String> listTargets = Collections.synchronizedList(new ArrayList<>());
    private final CountDownLatch closing = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile String statusBody;
    private volatile int listStatus = 200;
    private volatile String listBody;

    ScriptedGateway(String... models) throws IOException {
        configures(destination("openai-compatible", "openai-compatible", "ready"),
                destination("anthropic-api", "anthropic-api", "ready"));
        lists(models);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/status", exchange -> respond(exchange, 200, statusBody, null));
        server.createContext("/upstream/", exchange -> {
            String target = exchange.getRequestURI().toString();
            byte[] body = exchange.getRequestBody().readAllBytes();
            if (exchange.getRequestMethod().equals("GET")) {
                listTargets.add(target);
                respond(exchange, listStatus, listBody, null);
                return;
            }
            tasks.add(new Seen(target, JSON.readTree(body)));
            Consumer<HttpExchange> reply = script.poll();
            if (reply == null) {
                respond(exchange, 500, "{\"code\":\"upstream-status\",\"status\":500}", null);
            } else {
                reply.accept(exchange);
            }
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** @return one destination of the status document, with a daily budget of 200 calls of which 3 are used */
    static String destination(String id, String protocol, String key) {
        return "{\"id\":\"" + id + "\",\"protocol\":\"" + protocol + "\",\"key\":\"" + key + "\",\"budget\":"
                + "{\"daily\":{\"cap\":200,\"used\":3},\"monthly\":{\"cap\":2000,\"used\":41}}}";
    }

    /** Replace the destinations the gateway reports. */
    void configures(String... destinations) {
        reports("{\"schema\":\"rpg-engine.gateway-status/1\",\"destinations\":[" + String.join(",", destinations) + "]}");
    }

    /** Replace the whole status document. */
    void reports(String document) {
        statusBody = document;
    }

    /** Replace the models the provider lists. */
    void lists(String... models) {
        listAnswers(200, JSON.writeValueAsString(Map.of("data", Arrays.stream(models).map(id -> Map.of("id", id)).toList())));
    }

    /** Make the list route answer with {@code status} and {@code body}. */
    void listAnswers(int status, String body) {
        listBody = body;
        listStatus = status;
    }

    /** Make the list route answer with a provider's own error status, as the gateway words it. */
    void listFails(int status) {
        listAnswers(status, "{\"code\":\"upstream-status\",\"status\":" + status + "}");
    }

    /** Script one task answer with an exact status and body. */
    ScriptedGateway replies(int status, String body) {
        script.add(exchange -> respond(exchange, status, body, null));
        return this;
    }

    /** Script one refusal of the gateway itself. */
    ScriptedGateway refuses(int status, String code) {
        return replies(status, "{\"code\":\"" + code + "\"}");
    }

    /** Script one error status of the provider; {@code retryAfter} may be null. */
    ScriptedGateway fails(int status, String retryAfter) {
        script.add(exchange -> respond(exchange, status, "{\"code\":\"upstream-status\",\"status\":" + status + "}",
                retryAfter));
        return this;
    }

    /** Script one completed answer of the chat completions API holding {@code content}. */
    ScriptedGateway answers(String content) {
        return replies(200, completion(content, "stop"));
    }

    /** Script one request that never gets an answer until the server closes. */
    ScriptedGateway holds() {
        script.add(exchange -> {
            try {
                closing.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        return this;
    }

    /** Script one request whose connection closes without an answer. */
    ScriptedGateway dropsConnection() {
        script.add(HttpExchange::close);
        return this;
    }

    /** @return a chat completions body with one choice */
    static String completion(String content, String finishReason) {
        return JSON.writeValueAsString(Map.of("choices", List.of(Map.of("finish_reason", finishReason, "message",
                Map.of("role", "assistant", "content", content)))));
    }

    /** @return a copy of the task requests, oldest first */
    List<Seen> tasks() {
        synchronized (tasks) {
            return List.copyOf(tasks);
        }
    }

    /** @return a copy of the targets of the list reads, oldest first */
    List<String> listTargets() {
        synchronized (listTargets) {
            return List.copyOf(listTargets);
        }
    }

    /** @return the message contents of the last task request, oldest first */
    List<String> lastMessages() {
        List<String> contents = new ArrayList<>();
        tasks().getLast().body().path("messages").forEach(message -> contents.add(message.path("content").stringValue()));
        return contents;
    }

    private static void respond(HttpExchange exchange, int status, String body, String retryAfter) {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (retryAfter != null) {
                exchange.getResponseHeaders().set("Retry-After", retryAfter);
            }
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (IOException aborted) {
            // The client gave up, which some tests do on purpose.
        }
    }

    /** Stop the server and release held requests; a second call does nothing. */
    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            closing.countDown();
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
