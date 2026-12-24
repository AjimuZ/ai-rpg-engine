package org.rpgengine.inference.image;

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
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loopback HTTP double of the gateway in front of a hosted images API. Every reply is scripted by the test: this is a
 * fixture and not a provider, and it shows nothing about how a real one answers. Unscripted, a generation answers with a
 * provider error and the list names two models. It records the target and body of every generation and counts list reads.
 */
final class ScriptedImageApi implements AutoCloseable {
    private static final String BASE = "/upstream/openai-images/v1/";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Queue<Consumer<HttpExchange>> script = new ConcurrentLinkedQueue<>();
    private final List<String> generations = Collections.synchronizedList(new ArrayList<>());
    private final Semaphore arrived = new Semaphore(0);
    private final Semaphore listReads = new Semaphore(0);
    private final CountDownLatch closing = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile int listStatus;
    private volatile String listBody;

    ScriptedImageApi() throws IOException {
        lists("gpt-image-a", "gpt-text-b");
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext(BASE + "images/generations", exchange -> {
            generations.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            arrived.release();
            Consumer<HttpExchange> reply = script.poll();
            if (reply == null) {
                respond(exchange, 500, "{\"code\":\"upstream-status\",\"status\":500}");
            } else {
                reply.accept(exchange);
            }
        });
        server.createContext(BASE + "models", exchange -> {
            respond(exchange, listStatus, listBody);
            listReads.release();
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Script the next generation's answer. */
    ScriptedImageApi replies(int status, String body) {
        script.add(exchange -> respond(exchange, status, body));
        return this;
    }

    /** Script a successful answer holding these base64 images. */
    ScriptedImageApi answers(String... images) {
        return replies(200, JSON.writeValueAsString(Map.of("created", 1, "data",
                Arrays.stream(images).map(image -> Map.of("b64_json", image)).toList())));
    }

    /** Script an error status of the provider, as the gateway words it. */
    ScriptedImageApi fails(int status) {
        return replies(status, "{\"code\":\"upstream-status\",\"status\":" + status + "}");
    }

    /** Script a generation that gets no answer until the server closes. */
    ScriptedImageApi holds() {
        script.add(exchange -> {
            try {
                closing.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        return this;
    }

    /** Replace the models the provider lists. */
    void lists(String... models) {
        listAnswers(200, JSON.writeValueAsString(Map.of("data",
                Arrays.stream(models).map(id -> Map.of("id", id)).toList())));
    }

    /** Make the list route answer with this status and body. */
    void listAnswers(int status, String body) {
        listBody = body;
        listStatus = status;
    }

    /** @return the bodies of the generations received, oldest first */
    List<String> generations() {
        synchronized (generations) {
            return List.copyOf(generations);
        }
    }

    /** Wait until one more generation has arrived. */
    boolean awaitGeneration() throws InterruptedException {
        return arrived.tryAcquire(10, TimeUnit.SECONDS);
    }

    /** Wait until one more list read was answered. */
    boolean awaitList() throws InterruptedException {
        return listReads.tryAcquire(10, TimeUnit.SECONDS);
    }

    private static void respond(HttpExchange exchange, int status, String body) {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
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
