package org.rpgengine.inference.admission;

import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.OptionalLong;
import org.rpgengine.inference.ImageModelControl;
import org.rpgengine.inference.ImageServerFacts;
import org.rpgengine.inference.ModelServerControl;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Builds the admission coordinator and the lease executor when {@code engine.inference.admission.enabled}
 * is {@code true}. Without the switch no bean here exists, nothing reads the settings and behaviour is as
 * before; the {@link JdbcLeaseStore} component stays a passive bean that touches the database only when
 * called.
 *
 * <p>This only constructs; {@link TextResidencyConfiguration} adds the driver that runs the executor and the
 * link to the scheduler. Every value that is not an owner setting ({@link AdmissionOptions}) is a placeholder
 * fixed below and has not been measured.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(AdmissionConfiguration.Enabled.class)
class AdmissionConfiguration {
    /** Outlasts the longest load {@link #STATUS_ATTEMPTS} allows, because nothing can renew a lease during a load. */
    private static final Duration LEASE_TTL = Duration.ofMinutes(5);
    private static final Duration AGING_STEP = Duration.ofMinutes(1);
    private static final Duration STATUS_DELAY = Duration.ofSeconds(1);
    private static final Duration RECHECK = Duration.ofSeconds(5);
    private static final Duration TIME_CAP = Duration.ofMinutes(10);
    /** Four minutes at one check a second: the slowest load measured on the reference host took 164 s (docs/34 section 7). */
    private static final int STATUS_ATTEMPTS = 240;

    /** Reads the switch in code rather than an expression, which could echo a mistyped value. */
    static final class Enabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return AdmissionOptions.enabled(context.getEnvironment());
        }
    }

    /**
     * @param environment source of {@code engine.inference.admission.*}
     * @return the validated owner settings; an invalid one fails startup
     */
    @Bean
    AdmissionOptions admissionOptions(Environment environment) {
        return AdmissionOptions.from(environment);
    }

    /**
     * @param options the owner's budget
     * @param store the durable lease record
     * @return a coordinator that holds expired capacity until its model is confirmed unloaded, which the
     *         executor requires because it really loads models
     */
    @Bean
    AdmissionCoordinator admissionCoordinator(AdmissionOptions options, LeaseStore store) {
        AdmissionSettings settings = new AdmissionSettings(options.capacity(), LEASE_TTL, AGING_STEP,
                Map.of(Modality.TEXT, 1, Modality.IMAGE, 4, Modality.SPEECH, 4));
        return new AdmissionCoordinator(settings, store, Clock.systemUTC(), AdmissionCoordinator.Expiry.HOLDS_UNTIL_UNLOADED);
    }

    /**
     * @param text the text model server's control, present when {@code engine.inference.local.url} is set
     * @param image the packaged image worker's control, present when {@code engine.inference.image-worker.url} is set
     * @return the controls that exist. Without the worker an image batch ends {@code LOAD_FAILED}, as for an
     *         {@code a1111-http} server: a control that reported a checkpoint gone while its server still held it would
     *         let a text model load beside it. Without a local text server only images are leased, because text on any
     *         other backend uses no local memory. Speech has none until its worker exists.
     * @throws IllegalStateException when neither control exists, so the owner learns at startup that the switch has
     *         nothing to drive, or when there are several text controls and none can be preferred
     */
    @Bean
    AdmissionControls admissionControls(ObjectProvider<ModelServerControl> text, ObjectProvider<ImageModelControl> image) {
        ModelServerControl control = text.getIfUnique();
        ImageModelControl worker = image.getIfAvailable();
        boolean ambiguous = control == null && text.stream().findAny().isPresent();
        if (ambiguous || control == null && worker == null) {
            throw new IllegalStateException(AdmissionOptions.ENABLED + " needs exactly one model server control, or an "
                    + "image worker alone: engine.inference.local.url or engine.inference.image-worker.url provides one");
        }
        Map<Modality, ModelServerControl> controls = new EnumMap<>(Modality.class);
        if (control != null) {
            controls.put(Modality.TEXT, control);
        }
        if (worker != null) {
            controls.put(Modality.IMAGE, worker.control());
        }
        return new AdmissionControls(controls);
    }

    /**
     * @param servers the image server's facts, present when the packaged worker is configured
     * @return the free GPU memory as the image server sees it, because the packaged engine has no GPU and no driver tool;
     *         without that server, or when it does not know, this host's own {@code nvidia-smi}. Unknown when neither answers
     */
    @Bean
    GpuMemoryReading gpuMemoryReading(ObjectProvider<ImageServerFacts> servers) {
        HostGpuMemoryReading host = new HostGpuMemoryReading();
        ImageServerFacts server = servers.getIfUnique();
        return server == null ? host : serverFirst(server, host);
    }

    /** @return a reading that asks {@code host} only when {@code server} does not know */
    static GpuMemoryReading serverFirst(ImageServerFacts server, GpuMemoryReading host) {
        return () -> {
            OptionalLong free = server.freeGpuBytes();
            return free.isPresent() ? free : host.freeBytes();
        };
    }

    /**
     * @param options how long the window stays open
     * @return the executor's source of expected text demand, which {@link TextResidencyDriver} opens
     */
    @Bean
    ReadingWindow readingWindow(AdmissionOptions options) {
        return new ReadingWindow(Clock.systemUTC(), options.readingWindow());
    }

    /**
     * @param coordinator the leases
     * @param controls what holds each modality's models
     * @param reading free GPU memory
     * @param options headroom and patience
     * @param expected says when a text request is expected soon; no batch starts while it does
     * @return the executor, not started: the first {@link LeaseExecutor#start} belongs to {@link TextResidencyDriver}
     */
    @Bean
    LeaseExecutor leaseExecutor(AdmissionCoordinator coordinator, AdmissionControls controls, GpuMemoryReading reading,
            AdmissionOptions options, ReadingWindow expected) {
        LeaseExecutorSettings settings = new LeaseExecutorSettings(0, options.headroomBytes(), 0, STATUS_ATTEMPTS,
                STATUS_DELAY, RECHECK, options.patience(), TIME_CAP, options.unmeasuredExtraBytes());
        return new LeaseExecutor(coordinator, controls.byModality(), reading, expected, settings, Clock.systemUTC(),
                duration -> Thread.sleep(duration.toMillis()),
                lease -> options.sizes().isMeasured(lease.modality(), lease.model()));
    }
}
