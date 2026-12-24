package org.rpgengine.inference.image;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.rpgengine.inference.BackendCheck;
import org.rpgengine.inference.HostedDestinations;
import org.rpgengine.inference.ImageGenerationPort;
import org.rpgengine.inference.ImageHandle;
import org.rpgengine.inference.ImageProvenance;
import org.rpgengine.inference.ImageRequest;
import org.rpgengine.inference.ImageResult;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link ImageGenerationPort} over the image generation route of OpenAI, or of a server with the same API, always through
 * the gateway destination {@code openai-images} (P21.3-E.4).
 *
 * <p>Every call can be billed, so a job is sent once and never repeated. Jobs run one at a time on a single thread behind a
 * bounded queue. Closing the connection is the only stop signal: a cancelled or timed-out picture may still be finished
 * and billed, and it cannot reach the engine.
 *
 * <p>The API knows neither a seed nor steps nor guidance, so asking twice gives two pictures; the provenance repeats those
 * settings as they were requested, and the caller marks them as not applied. The negative prompt is sent as a sentence.
 * The provider applies its own content filter, which this adapter never relaxes.
 *
 * <p>Failures are fixed codes: {@code image-queue-full}, {@code image-model-required}, {@code image-model-unknown},
 * {@code image-request-refused} (size, model or content; the provider's text is discarded, so nobody can tell which),
 * {@code image-key-rejected}, {@code image-provider-limited}, {@code image-status}, {@code image-interrupted},
 * {@code image-shutdown}, those of {@link GatewayRefusals} and those of a picture that breaks {@link PngCheck}. The shapes
 * follow the provider's documentation of 24 December 2026; only a scripted server has answered them.
 */
final class OpenAiImageAdapter implements ImageGenerationPort, AutoCloseable {
    static final String BACKEND = "openai-images";
    static final String GENERATE_PATH = "/v1/images/generations";
    static final String MODELS_PATH = "/v1/models";
    /** The gateway profile's response bound, so that a body it would refuse is refused here too. */
    static final int MAX_RESPONSE_BYTES = 32 * 1024 * 1024;
    static final int MAX_LIST_BYTES = 8 * 1024 * 1024;
    /** A refusal is a few bytes; a provider's error body never reaches the engine. */
    private static final int MAX_ERROR_BYTES = 64 * 1024;
    /** Age after which {@link #models} reads the list again. */
    private static final Duration LIST_AGE = Duration.ofMinutes(15);
    private static final int MAX_BASE64_CHARACTERS = (PngCheck.MAX_BYTES + 2) / 3 * 4;

    /** The provider's list as last read. */
    private record Listing(List<String> names, long readAt) {
    }

    private final OpenAiImageSettings settings;
    private final HostedDestinations destinations;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient client;
    private final ThreadPoolExecutor worker;
    private final AtomicBoolean reading = new AtomicBoolean();
    private volatile Listing listing;

    /**
     * @param settings the gateway, the quality and the time bounds
     * @param destinations what the owner configured in the gateway; building this contacts nothing
     */
    OpenAiImageAdapter(OpenAiImageSettings settings, HostedDestinations destinations) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.destinations = Objects.requireNonNull(destinations, "destinations");
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(settings.controlTimeout()).build();
        worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(settings.maxQueued()),
                task -> {
                    Thread thread = new Thread(task, "openai-image");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    @Override
    public String backend() {
        return BACKEND;
    }

    /** The picture is made elsewhere, so no memory of this machine is involved. */
    @Override
    public boolean leased() {
        return false;
    }

    @Override
    public ImageHandle submit(ImageRequest request) {
        Job job = new Job(Objects.requireNonNull(request, "request"));
        try {
            worker.execute(job);
        } catch (RejectedExecutionException full) {
            job.finish(ImageResult.failed(worker.isShutdown() ? "image-shutdown" : "image-queue-full"));
        }
        return job;
    }

    /**
     * Read the gateway's status and the provider's list, which cost nothing. READY means that the key is accepted and the
     * model is listed, or that the server has no list; whether the account may generate with it shows only a paid picture.
     */
    @Override
    public Optional<BackendCheck> check(String model) {
        Objects.requireNonNull(model, "model");
        Optional<String> problem = destinations.problem(BACKEND);
        if (problem.isPresent()) {
            return Optional.of(BackendCheck.unreachable(problem.get()));
        }
        try {
            Optional<List<String>> names = list();
            return Optional.of(names.isEmpty() || names.get().contains(model) ? BackendCheck.ready()
                    : BackendCheck.failed("model-not-listed"));
        } catch (Failure failure) {
            return Optional.of(switch (failure.code) {
                case "image-key-rejected" -> BackendCheck.failed("key-rejected");
                case "image-malformed", "image-response-too-large" -> BackendCheck.failed("catalog-malformed");
                case "image-provider-limited" -> BackendCheck.unreachable("provider-rate-limited");
                case "image-timeout", "image-unreachable" -> BackendCheck.unreachable("provider-unreachable");
                default -> BackendCheck.unreachable("provider-error");
            });
        }
    }

    /**
     * Never waits: a first call, and one after {@link #LIST_AGE}, starts a read whose result a later call returns.
     *
     * @return the listed models whose name contains {@code image}, or all of them when none does, as on a server that
     *         offers nothing else; empty before the first answer
     */
    @Override
    public Optional<List<String>> models() {
        Listing known = listing;
        boolean old = known == null || System.nanoTime() - known.readAt() > LIST_AGE.toNanos();
        if (old && reading.compareAndSet(false, true)) {
            Thread.startVirtualThread(() -> {
                try {
                    list();
                } catch (Failure unread) {
                    // The next call asks again; an older list stays valid until then.
                } finally {
                    reading.set(false);
                }
            });
        }
        return Optional.ofNullable(known).map(found -> {
            List<String> pictures = found.names().stream()
                    .filter(name -> name.toLowerCase(Locale.ROOT).contains("image")).toList();
            return pictures.isEmpty() ? found.names() : pictures;
        });
    }

    /** Stop accepting jobs; queued jobs end failed with {@code image-shutdown}, a running one is left to its handle. */
    @Override
    public void close() {
        List<Runnable> waiting = new ArrayList<>();
        worker.shutdown();
        worker.getQueue().drainTo(waiting);
        for (Runnable task : waiting) {
            ((Job) task).finish(ImageResult.failed("image-shutdown"));
        }
    }

    /** A failure with its fixed code. */
    private static final class Failure extends Exception {
        private static final long serialVersionUID = 1L;
        private final String code;

        Failure(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    private final class Job implements ImageHandle, Runnable {
        private final ImageRequest request;
        private final CompletableFuture<ImageResult> result = new CompletableFuture<>();
        private boolean started;
        private boolean cancelRequested;
        private boolean ended;
        private CompletableFuture<HttpResponse<byte[]>> call;

        Job(ImageRequest request) {
            this.request = request;
        }

        @Override
        public CompletionStage<ImageResult> result() {
            return result.minimalCompletionStage();
        }

        @Override
        public boolean cancel() {
            CompletableFuture<HttpResponse<byte[]>> running;
            synchronized (this) {
                if (ended || result.isDone()) {
                    return false;
                }
                cancelRequested = true;
                if (!started) {
                    // The worker finds the job finished and skips it.
                    result.complete(ImageResult.cancelled());
                    return true;
                }
                running = call;
            }
            if (running != null) {
                running.cancel(true);
            }
            return true;
        }

        void finish(ImageResult outcome) {
            result.complete(outcome);
        }

        @Override
        public void run() {
            synchronized (this) {
                if (result.isDone()) {
                    return;
                }
                started = true;
            }
            ImageResult outcome;
            try {
                outcome = execute();
            } catch (Failure failure) {
                outcome = ImageResult.failed(failure.code);
            } catch (RuntimeException unexpected) {
                // The type is the only safe part: the message may hold the provider's text.
                outcome = ImageResult.failed("image-malformed");
            }
            synchronized (this) {
                ended = true;
                if (cancelRequested) {
                    // An acknowledged cancel never yields an image or an error; whatever came back is dropped.
                    outcome = ImageResult.cancelled();
                }
            }
            result.complete(outcome);
        }

        private ImageResult execute() throws Failure {
            if (request.model() == null) {
                // The API has no current model, and the owner has not said which one to pay for.
                throw new Failure("image-model-required");
            }
            HttpRequest.Builder generation = HttpRequest.newBuilder(settings.uri(GENERATE_PATH))
                    .header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body(request))));
            CompletableFuture<HttpResponse<byte[]>> pending;
            synchronized (this) {
                if (cancelRequested) {
                    return ImageResult.cancelled();
                }
                pending = send(generation, MAX_RESPONSE_BYTES, settings.generateTimeout());
                call = pending;
            }
            HttpResponse<byte[]> answer = await(pending, settings.generateTimeout());
            if (answer.statusCode() != 200) {
                throw new Failure(refusal(answer));
            }
            return accept(request, answer.body());
        }
    }

    private ObjectNode body(ImageRequest request) {
        String prompt = request.negativePrompt().isBlank() ? request.prompt()
                : request.prompt() + "\nDo not include: " + request.negativePrompt();
        return json.createObjectNode().put("model", request.model()).put("prompt", prompt)
                .put("size", request.width() + "x" + request.height()).put("quality", settings.quality())
                .put("output_format", "png").put("background", "opaque");
    }

    /**
     * Read the provider's list now and remember it.
     *
     * @return every listed model, sorted; empty when the server has no list
     */
    private Optional<List<String>> list() throws Failure {
        HttpResponse<byte[]> answer = await(send(HttpRequest.newBuilder(settings.uri(MODELS_PATH))
                .header("Accept", "application/json").GET(), MAX_LIST_BYTES, settings.controlTimeout()),
                settings.controlTimeout());
        if (answer.statusCode() != 200) {
            boolean absent = (answer.statusCode() == 404 || answer.statusCode() == 405)
                    && GatewayRefusals.code(json, answer.body()).equals(GatewayRefusals.UPSTREAM_STATUS);
            if (absent) {
                return Optional.empty();
            }
            throw new Failure(refusal(answer));
        }
        JsonNode data = parse(answer.body()).path("data");
        if (!data.isArray()) {
            throw new Failure("image-malformed");
        }
        List<String> names = new ArrayList<>();
        for (JsonNode model : data) {
            JsonNode id = model.path("id");
            // A name no request can carry could not be used, so it is not offered.
            if (id.isString() && ImageRequest.isModel(id.stringValue())) {
                names.add(id.stringValue());
            }
        }
        List<String> sorted = names.stream().distinct().sorted().toList();
        listing = new Listing(sorted, System.nanoTime());
        return Optional.of(sorted);
    }

    private JsonNode parse(byte[] answer) throws Failure {
        try {
            JsonNode root = json.readTree(answer);
            if (root == null || !root.isObject()) {
                throw new Failure("image-malformed");
            }
            return root;
        } catch (JacksonException malformed) {
            throw new Failure("image-malformed");
        }
    }

    /** Turn a generation answer into a validated result, or fail with the code of the first broken rule. */
    private ImageResult accept(ImageRequest request, byte[] answer) throws Failure {
        JsonNode data = parse(answer).path("data");
        if (!data.isArray() || data.size() != 1 || !data.get(0).path("b64_json").isString()) {
            throw new Failure("image-malformed");
        }
        String encoded = data.get(0).get("b64_json").stringValue();
        if (encoded.length() > MAX_BASE64_CHARACTERS) {
            throw new Failure("image-bad-png");
        }
        byte[] png;
        try {
            png = PngCheck.validate(Base64.getDecoder().decode(encoded), request.width(), request.height());
        } catch (IllegalArgumentException notBase64) {
            throw new Failure("image-bad-encoding");
        } catch (PngCheck.Invalid invalid) {
            throw new Failure(invalid.wrongSize() ? "image-wrong-size" : "image-bad-png");
        }
        return ImageResult.completed(png, new ImageProvenance(BACKEND, request.model(), null, null, request.seed(),
                request.steps(), request.guidance(), request.width(), request.height(),
                A1111ImageAdapter.sha256(request.prompt().getBytes(StandardCharsets.UTF_8)),
                A1111ImageAdapter.sha256(request.negativePrompt().getBytes(StandardCharsets.UTF_8)),
                A1111ImageAdapter.sha256(png), png.length));
    }

    /** The fixed code of an answer that is not 200: the gateway's own refusal, else the class of the provider's status. */
    private String refusal(HttpResponse<byte[]> answer) {
        String code = GatewayRefusals.code(json, answer.body());
        String known = GatewayRefusals.failure(code);
        if (known != null) {
            return known;
        }
        if (!code.equals(GatewayRefusals.UPSTREAM_STATUS)) {
            return "image-status";
        }
        return switch (answer.statusCode()) {
            case 400 -> "image-request-refused";
            case 401, 403 -> "image-key-rejected";
            case 402, 429 -> "image-provider-limited";
            case 404 -> "image-model-unknown";
            default -> "image-status";
        };
    }

    private CompletableFuture<HttpResponse<byte[]>> send(HttpRequest.Builder request, int limit, Duration deadline) {
        return client.sendAsync(request.timeout(deadline).build(),
                info -> new BoundedBody(info.statusCode() == 200 ? limit : MAX_ERROR_BYTES));
    }

    /** @return the complete answer; the bound covers connecting, the provider's work and the whole body */
    private static HttpResponse<byte[]> await(CompletableFuture<HttpResponse<byte[]>> pending, Duration deadline)
            throws Failure {
        try {
            return pending.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timedOut) {
            pending.cancel(true);
            throw new Failure("image-timeout");
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new Failure("image-interrupted");
        } catch (CancellationException cancelled) {
            throw new Failure("image-interrupted");
        } catch (ExecutionException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof BoundedBody.TooLarge) {
                    throw new Failure("image-response-too-large");
                }
                if (cause instanceof HttpTimeoutException) {
                    throw new Failure("image-timeout");
                }
            }
            throw new Failure("image-unreachable");
        }
    }
}
