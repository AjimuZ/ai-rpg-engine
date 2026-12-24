package org.rpgengine.inference.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.rpgengine.inference.catalog.HardwareProfileTest.fixtureBytes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.catalog.AdviceReport.ProfileState;
import org.rpgengine.inference.catalog.ModelAdvisor.Fit;
import org.rpgengine.inference.catalog.ModelAdvisor.Note;
import org.rpgengine.inference.catalog.ModelAdvisor.PresetName;

/** The report over the launcher's fixtures, and what a missing or damaged document becomes. */
class AdviceReportTest {
    private final ModelCatalog catalog = ModelCatalog.bundled();

    private static String oneLine(String fixture) throws IOException {
        return new String(fixtureBytes(fixture), StandardCharsets.UTF_8).replaceAll("[\\r\\n]", "");
    }

    private void assertNoAdvice(String document, ProfileState state) {
        AdviceReport report = AdviceReport.of(catalog, document);
        assertThat(report.state()).isEqualTo(state);
        assertThat(report.catalog()).isSameAs(catalog);
        assertThat(report.profile()).isNull();
        assertThat(report.advice()).isNull();
    }

    @Test
    void everyFixtureOnOneLineGivesTheAdvisorsOwnAdvice() throws IOException {
        for (String name : HardwareProfileTest.FIXTURES) {
            AdviceReport report = AdviceReport.of(catalog, oneLine(name));
            assertThat(report.state()).as(name).isEqualTo(ProfileState.READY);
            assertThat(report.profile()).as(name).isEqualTo(HardwareProfileTest.fixture(name));
            assertThat(report.advice()).as(name).isEqualTo(new ModelAdvisor().advise(catalog, report.profile()));
            report.advice().text().forEach(one -> assertThat(report.entry(one).id()).isEqualTo(one.entryId()));
        }
    }

    @Test
    void aMissingOrDamagedDocumentIsAStateAndNotAnError() throws IOException {
        assertNoAdvice(null, ProfileState.MISSING);
        assertNoAdvice(" \n", ProfileState.MISSING);
        String good = oneLine("reference-host");
        for (String damaged : new String[] {"{", "[]", "null", good + good, good.substring(0, good.length() / 2),
                good.replace("profile/1", "profile/2"), "\"" + "x".repeat(JsonFields.MAX_BYTES) + "\""}) {
            assertNoAdvice(damaged, ProfileState.INVALID);
        }
    }

    @Test
    void theProfileNamesTheCardAndTheMemoryTheAdvisorUsed() throws IOException {
        HardwareProfile driver = HardwareProfileTest.fixture("reference-host");
        assertThat(driver.gpuName()).isEqualTo("NVIDIA GeForce RTX 4070");
        assertThat(driver.gpuTotalMiB()).isEqualTo(12282L);
        assertThat(driver.gpuFreeMiB()).isEqualTo(11012L);
        assertThat(HardwareProfileTest.fixture("reference-host-gpu-visible").gpuFreeMiB())
                .as("the container's own view comes first").isEqualTo(10776L);
        HardwareProfile none = HardwareProfileTest.fixture("no-gpu");
        assertThat(none.gpuName()).isNull();
        assertThat(none.gpuTotalMiB()).isNull();
        assertThat(none.gpuFreeMiB()).isNull();
    }

    @Test
    void publicNamesAreLowerCaseAndSizesRoundUp() {
        assertThat(AdviceReport.wire(Fit.TOO_LARGE)).isEqualTo("too-large");
        assertThat(AdviceReport.wire(Note.CONTAINER_GPU_UNVERIFIED)).isEqualTo("container-gpu-unverified");
        assertThat(AdviceReport.wire(PresetName.CLOUD_FIRST)).isEqualTo("cloud-first");
        assertThat(AdviceReport.mib(0)).isZero();
        assertThat(AdviceReport.mib(1)).isEqualTo(1);
        assertThat(AdviceReport.mib(1L << 20)).isEqualTo(1);
        assertThat(AdviceReport.mib(8_821_373_056L)).isEqualTo(8413);
    }
}
