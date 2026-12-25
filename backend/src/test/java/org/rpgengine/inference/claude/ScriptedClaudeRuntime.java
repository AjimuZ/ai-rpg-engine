package org.rpgengine.inference.claude;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * In-process stand-in for the runtime container: protocol 1 of docs/33 section 4.1 over a real Unix socket, with one
 * script per task. It never runs a client and holds no credential. The event texts copy the members that
 * {@code tools/runtime_probe/test_claude_profile.py} asserts for the pinned client.
 */
final class ScriptedClaudeRuntime implements AutoCloseable {
    static final String MODEL = "claude-sonnet-5-5";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** One received task. */
    record Run(JsonNode header, String schema, String prompt) {
        String session() {
            return header.path("session").stringValue();
        }

        /** @return the conversation's identity, without {@code new:} or {@code resume:} */
        String conversation() {
            return session().substring(session().indexOf(':') + 1);
        }
    }

    /** What the runtime does with one task. */
    @FunctionalInterface
    interface Script {
        void play(Peer engine, Run run) throws IOException, InterruptedException;
    }

    /** The engine's end of one task, seen from the runtime. */
    static final class Peer {
        private final SocketChannel channel;
        private final InputStream in;

        private Peer(SocketChannel channel, InputStream in) {
            this.channel = channel;
            this.in = in;
        }

        void line(String line) throws IOException {
            ByteBuffer bytes = ByteBuffer.wrap((line + "\n").getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
        }

        void event(String json) throws IOException {
            line("event " + json);
        }

        void exit(int code, String reason) throws IOException {
            line("exit {\"code\":" + code + ",\"signal\":null,\"reason\":" + (reason == null ? "null" : "\"" + reason + "\"")
                    + ",\"stderrBytes\":0}");
        }

        /** Wait for the engine's interruption. @return false when it closed the connection instead */
        boolean interrupted() throws IOException {
            return "interrupt".equals(readLine(in));
        }
    }

    private final Path socket;
    private final ServerSocketChannel listener;
    private final Queue<Script> scripts = new ConcurrentLinkedQueue<>();
    private final List<Run> runs = new CopyOnWriteArrayList<>();
    private final List<String> retired = new CopyOnWriteArrayList<>();
    private final List<String> problems = new CopyOnWriteArrayList<>();
    private final AtomicInteger purges = new AtomicInteger();
    volatile int version = 1;
    volatile String client = ClaudeProtocol.CLIENT_VERSION;
    volatile String authMode = "subscription";
    volatile String signIn = "signed-in";
    volatile String loginExpiresAt;
    volatile boolean busy;
    volatile List<String> pairs = List.of(MODEL + "@high", "claude-opus-5-5@max", "claude-opus-5-5@high");
    /** Reason with which deletions are refused, or null to carry them out. */
    volatile String deletionRefusal;

    ScriptedClaudeRuntime(Path directory) throws IOException {
        socket = directory.resolve("rt.sock");
        listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        listener.bind(UnixDomainSocketAddress.of(socket));
        Thread.ofPlatform().daemon().name("scripted-runtime").start(() -> {
            try {
                while (true) {
                    SocketChannel channel = listener.accept();
                    Thread.ofPlatform().daemon().start(() -> serve(channel));
                }
            } catch (IOException closed) {
                // The test is over.
            }
        });
    }

    Path socket() {
        return socket;
    }

    /** Add the script of the next task. */
    ScriptedClaudeRuntime then(Script script) {
        scripts.add(script);
        return this;
    }

    /** Add a task that completes with {@code output}. */
    ScriptedClaudeRuntime completes(String output) {
        return then((engine, run) -> {
            engine.event(init(run.header().path("model").stringValue(), "none"));
            engine.event(answer());
            engine.event(completed(output, "0.0"));
            engine.exit(0, null);
        });
    }

    /** Add a task that fails with the client's error word. */
    ScriptedClaudeRuntime fails(String error, String terminal, int status) {
        return then((engine, run) -> {
            engine.event(init(run.header().path("model").stringValue(), "none"));
            engine.event(errorMessage(error));
            engine.event(failed(terminal, status));
            engine.exit(1, null);
        });
    }

    List<Run> runs() {
        return runs;
    }

    List<String> retired() {
        return retired;
    }

    int purges() {
        return purges.get();
    }

    /** @return requests that protocol 1 does not allow, and scripts that were missing */
    List<String> problems() {
        return problems;
    }

    // ---------------------------------------------------------------- events of the client

    static String init(String model, String keySource) {
        return "{\"type\":\"system\",\"subtype\":\"init\",\"model\":\"" + model + "\",\"tools\":[\"StructuredOutput\"],"
                + "\"mcp_servers\":[],\"plugins\":[],\"skills\":[],\"slash_commands\":[],\"apiKeySource\":\"" + keySource
                + "\"}";
    }

    static String answer() {
        return "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"thinking\",\"thinking\":\"\"},"
                + "{\"type\":\"tool_use\",\"name\":\"StructuredOutput\",\"input\":{}}]}}";
    }

    static String errorMessage(String error) {
        return "{\"type\":\"assistant\",\"error\":\"" + error
                + "\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"private client diagnostic\"}]}}";
    }

    static String completed(String output, String cost) {
        return "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"terminal_reason\":\"completed\","
                + "\"api_error_status\":null,\"structured_output\":" + output + ",\"total_cost_usd\":" + cost + "}";
    }

    static String failed(String terminal, int status) {
        return "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":true,\"terminal_reason\":\"" + terminal
                + "\",\"api_error_status\":" + (status == 0 ? "null" : status) + ",\"total_cost_usd\":0}";
    }

    static String limit(String status, long resetsAt, boolean overage) {
        return "{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"status\":\"" + status + "\",\"resetsAt\":" + resetsAt
                + ",\"rateLimitType\":\"five_hour\",\"isUsingOverage\":" + overage + "}}";
    }

    // ---------------------------------------------------------------- server

    private void serve(SocketChannel channel) {
        try (channel) {
            InputStream in = Channels.newInputStream(channel);
            String line = readLine(in);
            if (line == null) {
                return;
            }
            JsonNode header = JSON.readTree(line);
            Peer engine = new Peer(channel, in);
            if (line.length() >= 4096 || header.path("v").intValue() != 1) {
                problems.add("header");
            }
            switch (header.path("op").stringValue()) {
                case "status" -> engine.line("status " + status());
                case "purge" -> delete(engine, header, 2, purges::incrementAndGet);
                case "retire" -> delete(engine, header, 3, () -> retired.add(header.path("session").stringValue()));
                case "run" -> run(engine, header, in);
                default -> problems.add("operation");
            }
        } catch (IOException | InterruptedException closed) {
            // The engine closed the connection.
        } catch (RuntimeException broken) {
            problems.add(broken.toString());
        }
    }

    private void run(Peer engine, JsonNode header, InputStream in) throws IOException, InterruptedException {
        if (header.size() != 8) {
            problems.add("members of run");
        }
        String schema = new String(in.readNBytes(header.path("schemaBytes").intValue()), StandardCharsets.UTF_8);
        String prompt = new String(in.readNBytes(header.path("promptBytes").intValue()), StandardCharsets.UTF_8);
        Run run = new Run(header, schema, prompt);
        runs.add(run);
        Script script = scripts.poll();
        if (script == null) {
            problems.add("a task without a script");
            engine.exit(1, null);
            return;
        }
        script.play(engine, run);
    }

    private void delete(Peer engine, JsonNode header, int members, Runnable deletion) throws IOException {
        if (header.size() != members) {
            problems.add("members of a deletion");
        }
        String refusal = deletionRefusal;
        if (refusal != null) {
            engine.line("refused {\"reason\":\"" + refusal + "\"}");
            return;
        }
        deletion.run();
        engine.line("done {\"removed\":1}");
    }

    private String status() {
        return JSON.createObjectNode().put("v", version).put("client", client).put("authMode", authMode)
                .put("signIn", signIn).put("loginExpiresAt", loginExpiresAt).put("busy", busy)
                .set("pairs", JSON.valueToTree(pairs)).toString();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        while (true) {
            int next = in.read();
            if (next < 0) {
                return null;
            }
            if (next == '\n') {
                return line.toString(StandardCharsets.UTF_8);
            }
            line.write(next);
        }
    }

    @Override
    public void close() throws IOException {
        listener.close();
    }
}
