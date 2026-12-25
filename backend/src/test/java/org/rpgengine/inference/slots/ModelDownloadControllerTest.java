package org.rpgengine.inference.slots;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.ModelDownloads;
import org.rpgengine.inference.ModelDownloads.Job;
import org.rpgengine.inference.ModelDownloads.JobState;
import org.rpgengine.inference.ModelDownloads.ModelState;
import org.rpgengine.inference.ModelDownloads.Outcome;
import org.rpgengine.inference.ModelDownloads.Refusal;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.catalog.CatalogEntry;
import org.rpgengine.inference.catalog.ModelCatalog;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The download routes over the bundled catalog, a scripted service and a recorded task port. Nothing is downloaded. */
class ModelDownloadControllerTest {
    private static final List<CatalogEntry> CATALOG = ModelCatalog.bundled().entries();
    private static final CatalogEntry TEXT = first(CatalogEntry.Kind.TEXT);
    private static final CatalogEntry IMAGE = first(CatalogEntry.Kind.IMAGE);

    private final JsonMapper json = JsonMapper.builder().build();
    private final ModelDownloads service = mock(ModelDownloads.class);
    private final NarrationTaskPort tasks = mock(NarrationTaskPort.class);

    private static CatalogEntry first(CatalogEntry.Kind kind) {
        return CATALOG.stream().filter(entry -> entry.kind() == kind).findFirst().orElseThrow();
    }

    private ModelDownloadController controller(boolean withService) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("tasks", tasks);
        if (withService) {
            beans.registerSingleton("downloads", service);
        }
        return new ModelDownloadController(beans.getBeanProvider(ModelDownloads.class),
                beans.getBeanProvider(NarrationTaskPort.class));
    }

    private static MockHttpServletRequest owner(String body) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, UUID.randomUUID());
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private JsonNode body(ResponseEntity<?> answer, int status) {
        assertThat(answer.getStatusCode().value()).isEqualTo(status);
        return json.readTree(json.writeValueAsString(answer.getBody()));
    }

    private void refused(ResponseEntity<?> answer, int status, String code) {
        assertThat(body(answer, status)).isEqualTo(json.readTree("{\"code\":\"" + code + "\"}"));
    }

    private static String request(CatalogEntry entry) {
        return "{\"model\":\"" + entry.id() + "\",\"license\":\"" + entry.license().id() + "\"}";
    }

    private static Job job(String id, CatalogEntry entry, JobState state) {
        return new Job(id, entry.id(), state, 5, 9, state == JobState.FAILED ? "digest-mismatch" : null);
    }

    private void knows(Job job) {
        when(service.read()).thenReturn(Optional.of(new ModelDownloads.Status(Map.of(), 7L, job)));
    }

    @Test
    void requestsWithoutTheOwnerReachNothing() {
        ModelDownloadController controller = controller(true);
        MockHttpServletRequest stranger = new MockHttpServletRequest();
        stranger.setContent(request(TEXT).getBytes(StandardCharsets.UTF_8));
        refused(controller.downloads(stranger), 403, "LOCAL_ADMISSION_DENIED");
        refused(controller.start(stranger), 403, "LOCAL_ADMISSION_DENIED");
        refused(controller.cancel(stranger), 403, "LOCAL_ADMISSION_DENIED");
        verifyNoInteractions(service, tasks);
    }

    @Test
    void aStartWithoutLocalBackendsShowsTheCatalogAndDownloadsNothing() {
        ModelDownloadController controller = controller(false);
        JsonNode shown = body(controller.downloads(owner("")), 200);
        assertThat(shown.get("service").stringValue()).isEqualTo("not-configured");
        assertThat(shown.get("freeBytes").isNull()).isTrue();
        assertThat(shown.get("job").isNull()).isTrue();
        List<String> ids = new ArrayList<>();
        shown.get("models").forEach(model -> {
            ids.add(model.get("id").stringValue());
            assertThat(model.get("state").isNull()).isTrue();
        });
        assertThat(ids).isEqualTo(CATALOG.stream().map(CatalogEntry::id).toList());
        refused(controller.start(owner(request(TEXT))), 503, "MODEL_DOWNLOAD_UNAVAILABLE");
        refused(controller.cancel(owner("{}")), 503, "MODEL_DOWNLOAD_UNAVAILABLE");
        verifyNoInteractions(tasks);
    }

    @Test
    void aSilentServiceIsNamedAndTheCatalogStaysVisible() {
        when(service.read()).thenReturn(Optional.empty());
        JsonNode shown = body(controller(true).downloads(owner("")), 200);
        assertThat(shown.get("service").stringValue()).isEqualTo("unreachable");
        assertThat(shown.get("models")).hasSize(CATALOG.size());
    }

    @Test
    void theListJoinsCatalogFactsWithTheStateOfTheFiles() {
        when(service.read()).thenReturn(Optional.of(new ModelDownloads.Status(Map.of(TEXT.id(), ModelState.INSTALLED,
                "a-model-of-another-catalog", ModelState.MISSING), 1234L, job("job-1", IMAGE, JobState.RUNNING))));
        JsonNode shown = body(controller(true).downloads(owner("")), 200);

        assertThat(shown.get("service").stringValue()).isEqualTo("ready");
        assertThat(shown.get("freeBytes").longValue()).isEqualTo(1234L);
        assertThat(shown.get("job")).isEqualTo(json.readTree("{\"id\":\"job-1\",\"model\":\"" + IMAGE.id()
                + "\",\"state\":\"running\",\"receivedBytes\":5,\"totalBytes\":9,\"error\":null}"));
        assertThat(shown.toString()).doesNotContain("a-model-of-another-catalog");
        for (JsonNode model : shown.get("models")) {
            CatalogEntry entry = CATALOG.stream().filter(one -> one.id().equals(model.get("id").stringValue())).findFirst()
                    .orElseThrow();
            assertThat(model.get("kind").stringValue()).isEqualTo(entry.kind() == CatalogEntry.Kind.TEXT ? "text" : "image");
            assertThat(model.get("name").stringValue()).isEqualTo(entry.displayName());
            assertThat(model.get("bytes").longValue())
                    .isEqualTo(entry.files().stream().mapToLong(CatalogEntry.ModelFile::bytes).sum()).isPositive();
            assertThat(model.get("license").get("id").stringValue()).isEqualTo(entry.license().id());
            assertThat(model.get("license").get("url").stringValue()).startsWith("https://");
            assertThat(model.get("source").stringValue()).startsWith("https://");
            assertThat(model.get("attribution").stringValue()).isEqualTo(entry.attribution());
            List<String> notes = new ArrayList<>();
            model.get("notes").forEach(note -> notes.add(note.stringValue()));
            assertThat(notes).isEqualTo(entry.contentNotes());
            if (entry.id().equals(TEXT.id())) {
                assertThat(model.get("state").stringValue()).isEqualTo("installed");
            } else {
                assertThat(model.get("state").isNull()).as("the service did not name it").isTrue();
            }
        }
        verifyNoInteractions(tasks);
    }

    @Test
    void aConfirmedRequestStartsTheDownload() {
        when(service.start(TEXT.id(), TEXT.license().id()))
                .thenReturn(Outcome.accepted(job("job-1", TEXT, JobState.RUNNING)));
        JsonNode started = body(controller(true).start(owner(request(TEXT))), 202);
        assertThat(started.get("job").get("model").stringValue()).isEqualTo(TEXT.id());
        assertThat(started.get("job").get("state").stringValue()).isEqualTo("running");
        verify(service, times(1)).start(TEXT.id(), TEXT.license().id());
    }

    @Test
    void anUnknownModelOrAnotherLicenseNeverReachesTheService() {
        ModelDownloadController controller = controller(true);
        refused(controller.start(owner("{\"model\":\"no-such-model\",\"license\":\"mit\"}")), 404,
                "MODEL_DOWNLOAD_UNKNOWN_MODEL");
        refused(controller.start(owner("{\"model\":\"" + TEXT.id() + "\",\"license\":\"another-license\"}")), 409,
                "MODEL_DOWNLOAD_LICENSE_CHANGED");
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "[]", "null", "{}", "{\"model\":\"x\"}", "{\"model\":\"x\",\"license\":1}",
            "{\"model\":\"x\",\"license\":\"y\",\"url\":\"https://example.org\"}",
            "{\"model\":\"x\",\"model\":\"x\",\"license\":\"y\"}", "{\"model\":"})
    void aStartOutsideTheDocumentedObjectIsRefused(String body) {
        refused(controller(true).start(owner(body)), 400, "MODEL_DOWNLOAD_INVALID");
        verifyNoInteractions(service);
    }

    @Test
    void aLongBodyIsRefused() {
        refused(controller(true).start(owner(request(TEXT) + " ".repeat(1024))), 400, "MODEL_DOWNLOAD_INVALID");
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @CsvSource({"UNKNOWN_MODEL, 404, MODEL_DOWNLOAD_UNKNOWN_MODEL", "LICENSE_CHANGED, 409, MODEL_DOWNLOAD_LICENSE_CHANGED",
            "BUSY, 409, MODEL_DOWNLOAD_BUSY", "INSTALLED, 409, MODEL_DOWNLOAD_INSTALLED",
            "FILE_CONFLICT, 409, MODEL_DOWNLOAD_FILE_CONFLICT", "NOT_RUNNING, 409, MODEL_DOWNLOAD_NOT_RUNNING",
            "UNAVAILABLE, 503, MODEL_DOWNLOAD_UNAVAILABLE"})
    void everyRefusalHasItsStatusAndCode(Refusal refusal, int status, String code) {
        when(service.start(TEXT.id(), TEXT.license().id())).thenReturn(Outcome.refused(refusal));
        when(service.cancel()).thenReturn(Outcome.refused(refusal));
        refused(controller(true).start(owner(request(TEXT))), status, code);
        refused(controller(true).cancel(owner("{}")), status, code);
    }

    @Test
    void aCancelTakesNoArguments() {
        when(service.cancel()).thenReturn(Outcome.accepted(job("job-1", TEXT, JobState.RUNNING)));
        ModelDownloadController controller = controller(true);
        refused(controller.cancel(owner("{\"model\":\"" + TEXT.id() + "\"}")), 400, "MODEL_DOWNLOAD_INVALID");
        verify(service, never()).cancel();
        assertThat(body(controller.cancel(owner("{}")), 202).get("job").get("id").stringValue()).isEqualTo("job-1");
    }

    @Test
    void theLocalTextServerIsToldOnceAboutEachCompletedTextModel() {
        ModelDownloadController controller = controller(true);
        for (Job quiet : List.of(job("job-1", TEXT, JobState.RUNNING), job("job-2", TEXT, JobState.FAILED),
                job("job-3", TEXT, JobState.CANCELLED), job("job-4", IMAGE, JobState.COMPLETED))) {
            knows(quiet);
            controller.downloads(owner(""));
        }
        verify(tasks, never()).refreshModels(anyString());

        knows(job("job-5", TEXT, JobState.COMPLETED));
        controller.downloads(owner(""));
        controller.downloads(owner(""));
        verify(tasks, times(1)).refreshModels("local");

        knows(job("job-6", TEXT, JobState.COMPLETED));
        controller.downloads(owner(""));
        verify(tasks, times(2)).refreshModels("local");
    }
}
