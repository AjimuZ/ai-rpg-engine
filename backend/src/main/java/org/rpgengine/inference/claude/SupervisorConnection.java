package org.rpgengine.inference.claude;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * One connection to the runtime's private Unix socket, which carries exactly one operation of protocol 1 (docs/33
 * section 4.1): the request is written once and the answer is read as lines {@code KIND SPACE JSON LF}.
 *
 * <p>A daemon thread reads the lines into a small queue. A full queue stops the reading, so a runtime that writes faster
 * than the adapter reads is held back instead of filling the memory. Closing the connection is itself a message: during a
 * task it makes the runtime stop the client, so a crashed engine cannot leave a paid task running.
 *
 * <p>{@link #send}, {@link #interrupt} and {@link #poll} belong to one thread; {@link #close} may be called by any.
 */
final class SupervisorConnection implements AutoCloseable {
    /** Longest accepted line: one event of 1 MiB, which is the runtime's own limit, and its kind. */
    static final int MAX_LINE = (1 << 20) + 16;
    private static final int PENDING_LINES = 64;
    private static final Set<String> KINDS = Set.of(ClaudeProtocol.STATUS, ClaudeProtocol.EVENT, ClaudeProtocol.EXIT,
            ClaudeProtocol.DONE, ClaudeProtocol.REFUSED);

    /**
     * One line of the answer.
     *
     * @param kind one of the kinds of protocol 1
     * @param body its JSON object, unchecked beyond being one
     */
    record Line(String kind, JsonNode body) {
    }

    @FunctionalInterface
    private interface Step {
        void run() throws IOException;
    }

    private final SocketChannel channel;
    private final Duration limit;
    /** Lines in order of arrival, then the one {@link SupervisorException} that ended the reading. */
    private final ArrayBlockingQueue<Object> received = new ArrayBlockingQueue<>(PENDING_LINES);
    private final Thread reader;
    private SupervisorException ended;

    /**
     * Connect and start reading.
     *
     * @param socket the runtime's socket file
     * @param limit bound for connecting and for each write
     * @throws SupervisorException {@code runtime-unreachable}
     */
    SupervisorConnection(Path socket, Duration limit) throws SupervisorException {
        this.limit = limit;
        SocketChannel opened = null;
        try {
            opened = SocketChannel.open(StandardProtocolFamily.UNIX);
            SocketChannel connecting = opened;
            within(connecting, limit, () -> connecting.connect(UnixDomainSocketAddress.of(socket)));
        } catch (IOException | RuntimeException failed) {
            closeQuietly(opened);
            throw new SupervisorException("runtime-unreachable");
        }
        channel = opened;
        reader = Thread.ofPlatform().daemon().name("claude-runtime-reader").start(this::read);
    }

    /** Run one blocking step; when it outlasts the limit the channel is closed, which ends it with an exception. */
    private static void within(SocketChannel channel, Duration limit, Step step) throws IOException {
        AtomicBoolean done = new AtomicBoolean();
        Thread watchdog = Thread.ofPlatform().daemon().name("claude-runtime-watchdog").start(() -> {
            try {
                Thread.sleep(limit);
                if (!done.get()) {
                    channel.close();
                }
            } catch (InterruptedException | IOException finished) {
                // Interrupted means the step finished in time.
            }
        });
        try {
            step.run();
        } finally {
            done.set(true);
            watchdog.interrupt();
        }
    }

    /**
     * Write all parts, in order.
     *
     * @throws SupervisorException {@code connection-lost} when not everything could be written. The runtime can refuse a
     *         request before it has read all of it, so {@link #poll} may still return its reason.
     */
    void send(byte[]... parts) throws SupervisorException {
        ByteBuffer[] buffers = Arrays.stream(parts).map(ByteBuffer::wrap).toArray(ByteBuffer[]::new);
        try {
            within(channel, limit, () -> {
                while (Arrays.stream(buffers).anyMatch(ByteBuffer::hasRemaining)) {
                    channel.write(buffers);
                }
            });
        } catch (IOException | RuntimeException failed) {
            throw new SupervisorException("connection-lost");
        }
    }

    /**
     * Ask the runtime to stop the running task. Its closing line confirms the stop.
     *
     * @throws SupervisorException {@code connection-lost}
     */
    void interrupt() throws SupervisorException {
        send("interrupt\n".getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * @param nanos longest wait
     * @return the next line, or null when none arrived in time
     * @throws SupervisorException when no further line can arrive: {@code connection-lost}, {@code frame-too-large} or
     *         {@code frame-invalid}; repeated by every later call
     * @throws InterruptedException when interrupted while waiting
     */
    Line poll(long nanos) throws SupervisorException, InterruptedException {
        if (ended != null) {
            throw ended;
        }
        Object next = received.poll(nanos, TimeUnit.NANOSECONDS);
        if (next instanceof SupervisorException end) {
            ended = end;
            throw end;
        }
        return (Line) next;
    }

    /** Close the connection and end its reader; idempotent. */
    @Override
    public void close() {
        closeQuietly(channel);
        reader.interrupt();
    }

    private static void closeQuietly(SocketChannel channel) {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException ignored) {
                // Nothing more can be done with it.
            }
        }
    }

    private void read() {
        try {
            SupervisorException end;
            try {
                InputStream in = new BufferedInputStream(input(channel), 1 << 16);
                while (true) {
                    received.put(parse(line(in)));
                }
            } catch (SupervisorException invalid) {
                end = invalid;
            } catch (IOException | RuntimeException lost) {
                end = new SupervisorException("connection-lost");
            }
            received.put(end);
        } catch (InterruptedException closed) {
            // The adapter closed the connection and reads nothing more.
        }
    }

    /*
     * Direct stream adapter. Channels.newInputStream locks the channel's blocking lock on some JDK lines, which would
     * stall an interrupt behind a blocked read; a SocketChannel itself allows one reader beside one writer.
     */
    private static InputStream input(SocketChannel channel) {
        return new InputStream() {
            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return len == 0 ? 0 : channel.read(ByteBuffer.wrap(b, off, len));
            }
        };
    }

    /** @return the bytes before the next LF; a rest without one is no line, because the runtime ends each with it */
    private static byte[] line(InputStream in) throws IOException, SupervisorException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        while (true) {
            int next = in.read();
            if (next < 0) {
                throw new SupervisorException("connection-lost");
            }
            if (next == '\n') {
                return line.toByteArray();
            }
            if (line.size() == MAX_LINE) {
                throw new SupervisorException("frame-too-large");
            }
            line.write(next);
        }
    }

    private static Line parse(byte[] line) throws SupervisorException {
        int space = 0;
        while (space < line.length && line[space] != ' ') {
            space++;
        }
        String kind = new String(line, 0, space, StandardCharsets.ISO_8859_1);
        if (space == line.length || !KINDS.contains(kind)) {
            throw new SupervisorException("frame-invalid");
        }
        JsonNode body;
        try {
            body = ClaudeProtocol.JSON.readTree(Arrays.copyOfRange(line, space + 1, line.length));
        } catch (JacksonException malformed) {
            throw new SupervisorException("frame-invalid");
        }
        if (body == null || !body.isObject()) {
            throw new SupervisorException("frame-invalid");
        }
        return new Line(kind, body);
    }
}
