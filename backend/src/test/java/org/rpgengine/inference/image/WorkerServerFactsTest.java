package org.rpgengine.inference.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The worker's facts are clean values or nothing: no answer, however odd or late, throws or yields a guess. */
class WorkerServerFactsTest {
    private static final long MIB = 1024L * 1024L;
    private ScriptedImageWorker worker;
    private WorkerServerFacts facts;

    @BeforeEach
    void start() throws IOException {
        worker = new ScriptedImageWorker();
        facts = new WorkerServerFacts(settings(worker.url()));
    }

    @AfterEach
    void stop() {
        worker.close();
    }

    private static WorkerSettings settings(String url) {
        return new WorkerSettings(url, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5), 1);
    }

    @Test
    void aWholeNumberOfMebibytesBecomesBytes() {
        assertThat(facts.freeGpuBytes()).hasValue(10969 * MIB);
        worker.freeMiB("0");
        assertThat(facts.freeGpuBytes()).as("a full card is a reading").hasValue(0);
        worker.freeMiB("16777216");
        assertThat(facts.freeGpuBytes()).hasValue(16777216 * MIB);
        assertThat(worker.jobCalls()).as("a reading starts no job").isEmpty();
    }

    @Test
    void anythingElseIsUnknown() {
        for (String value : new String[] {"null", "-1", "10.5", "\"10969\"", "16777217", "99999999999999999999", "[1]", "true"}) {
            worker.freeMiB(value);
            assertThat(facts.freeGpuBytes()).as(value).isEmpty();
        }
        for (String body : new String[] {"{}", "[]", "", "not json", "10969"}) {
            worker.replyNext("/v1/gpu", 200, body);
            assertThat(facts.freeGpuBytes()).as(body).isEmpty();
        }
        worker.refuseNext("/v1/gpu", 500, "internal-error");
        assertThat(facts.freeGpuBytes()).isEmpty();
        worker.replyNext("/v1/gpu", 200, "{\"freeMiB\": 1, \"padding\": \"" + "x".repeat(8 * 1024) + "\"}");
        assertThat(facts.freeGpuBytes()).as("an answer over the size limit").isEmpty();
    }

    @Test
    void aLateAnswerIsUnknownAndDoesNotHoldTheCaller() {
        worker.holdGpuReadings();
        var impatient = new WorkerServerFacts(settings(worker.url()), Duration.ofMillis(200));
        long start = System.nanoTime();
        assertThat(impatient.freeGpuBytes()).isEmpty();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
        worker.release();
    }

    @Test
    void anAbsentWorkerGivesNoFacts() {
        String url = worker.url();
        worker.close();
        var absent = new WorkerServerFacts(settings(url));
        assertThat(absent.freeGpuBytes()).isEmpty();
        assertThat(absent.checkpoints()).isEmpty();
    }

    @Test
    void theInstalledCheckpointsAreTheWorkersList() {
        assertThat(facts.checkpoints()).hasValueSatisfying(files -> assertThat(files).containsExactlyInAnyOrder(
                ScriptedImageWorker.RECOMMENDED_FILE, ScriptedImageWorker.BASE_FILE, ScriptedImageWorker.OWNER_FILE));
        worker.replyNext("/v1/models", 200, "{\"checkpoints\": []}");
        assertThat(facts.checkpoints()).as("an empty directory is an answer").hasValueSatisfying(
                files -> assertThat(files).isEmpty());
        for (String body : new String[] {"{}", "{\"checkpoints\": null}", "{\"checkpoints\": {\"a\": 1}}",
                "{\"checkpoints\": [\"a.safetensors\", 7]}"}) {
            worker.replyNext("/v1/models", 200, body);
            assertThat(facts.checkpoints()).as(body).isEmpty();
        }
        worker.refuseNext("/v1/models", 503, "unavailable");
        assertThat(facts.checkpoints()).isEmpty();
    }
}
