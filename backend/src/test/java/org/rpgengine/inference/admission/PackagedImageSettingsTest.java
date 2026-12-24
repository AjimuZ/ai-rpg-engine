package org.rpgengine.inference.admission;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * The admission settings that {@code compose.images.yaml} gives the packaged engine, read by the real option
 * parser on the reference host's budget (ADR 0060). The values are repeated here because the backend build does
 * not see the Compose files; {@code test_launcher.py} and {@code test_compose.py} pin the files themselves.
 * Every size is calculated and none was measured, so this proves the arithmetic and not that an image loads.
 */
class PackagedImageSettingsTest {
    private static final long MIB = 1024L * 1024L;
    /** The reference card's 12,282 MiB less the 1,313 MiB its desktop held. */
    private static final long BUDGET_MIB = 10_969;
    /** An empty text demand is what Compose passes when the owner sets none. */
    private static final Map<String, String> OVERLAY = Map.of(
            "enabled", "true", "gpu-budget-mib", Long.toString(BUDGET_MIB), "ram-budget-mib", "7000", "headroom-mib", "256",
            "unmeasured-extra-headroom-mib", "512", "image-gpu-demand-mib", "9344", "text-gpu-demand-mib", "");

    private static AdmissionOptions options(Map<String, String> settings) {
        MockEnvironment environment = new MockEnvironment();
        settings.forEach((name, value) -> environment.setProperty(AdmissionOptions.PREFIX + name, value));
        assertThat(AdmissionOptions.enabled(environment)).isTrue();
        return AdmissionOptions.from(environment);
    }

    /** What the card must have free before a model without a recorded size loads. */
    private static long needed(AdmissionOptions options, Demand demand) {
        return demand.gpuBytes() + options.headroomBytes() + options.unmeasuredExtraBytes();
    }

    @Test
    void theOverlaySettingsLeaveRoomForAnImageOnTheReferenceCard() {
        AdmissionOptions options = options(OVERLAY);

        assertThat(options.capacity()).isEqualTo(new Demand(BUDGET_MIB * MIB, 7000 * MIB));
        // An image takes the whole RAM budget, so no text model holds a lease beside it.
        assertThat(options.imageDemand()).isEqualTo(new Demand(9344 * MIB, 7000 * MIB));
        assertThat(needed(options, options.imageDemand())).isEqualTo(10_112 * MIB).isLessThanOrEqualTo(BUDGET_MIB * MIB);
    }

    @Test
    void anEmptyTextDemandIsTheWholeBudgetWhichNoUnmeasuredTextModelCanPass() {
        AdmissionOptions options = options(OVERLAY);

        assertThat(options.textDemand()).isEqualTo(options.capacity());
        assertThat(needed(options, options.textDemand())).isGreaterThan(BUDGET_MIB * MIB);
    }
}
