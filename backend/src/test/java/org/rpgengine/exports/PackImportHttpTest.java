package org.rpgengine.exports;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real HTTP and PostgreSQL acceptance of the import and export routes (P16.2-D): an uploaded pack is previewed without a
 * write, confirmed once and played; refused uploads leave nothing; a downloaded bundle imports with the same content
 * hash; and a campaign export needs a named audience. The owner identity is this class's own, so its sessions do not
 * count against the session limit of another suite's application context.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "engine.http.owner-id=00000000-0000-0000-0000-0000000162d0")
class PackImportHttpTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000162d0");
    private static final UUID STRANGER = UUID.fromString("00000000-0000-0000-0000-0000000162d9");
    private static final String IMPORTS = "/api/v1/packs/imports";
    private static final String ZIP = "application/zip";
    private static final String JSON_TYPE = "application/json";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private PackImports imports;
    @Autowired private AdventureBundles bundles;
    @Autowired private PackRegistry registry;
    @Autowired private CampaignCreationService creation;
    @Autowired private JdbcTemplate jdbc;
    @LocalServerPort private int httpPort;
    private String cookie;
    private String csrf;

    /** Construct the injected fixture; unavailable infrastructure fails context startup. */
    PackImportHttpTest() { }

    /** Start with two owner profiles, no adventure, no held preview and one browser session. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        for (UUID owner : new UUID[] {OWNER, STRANGER}) {
            jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                    + "values (?, 'Owner', 'en', now(), now())", owner);
        }
        Reply session = send("GET", "/api/v1/session", null, null, 0);
        assertEquals(200, session.status(), session.head());
        cookie = session.header("Set-Cookie").split(";", 2)[0];
        csrf = session.json().get("csrfToken").asString();
    }

    /** Forget the held preview, which outlives a test in the shared context, and remove disposable rows. */
    @AfterEach
    void clear() {
        imports.pending(OWNER).ifPresent(held -> imports.discard(OWNER, held.importId()));
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, actor_episode, actor_life_change, "
                + "encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, memory_summary_job, relationship_change, faction_clock_change, learned_recipe, canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, narration_publication, presentation_event, presentation_job, campaign_stream_message, campaign_stream_head, campaign_known_fact, campaign_known_quest, campaign_creation, character_state, item_instance, "
                + "learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, quest_plan_artifact, ai_job_attempt, "
                + "ai_job, planning_snapshot, query_epoch, campaign_mutation_lease, operation_random_draw, "
                + "campaign_random_seed, canonical_outbox, campaign_checkpoint, reward_settlement, campaign_event, "
                + "operation_journal, actor_resource, actor, presentation_campaign_settings, campaign, "
                + "content_revision_report, content_revision_file, content_revision, adventure_workspace, "
                + "identity_owner_profile");
    }

    /**
     * A plain pack is reported without a write and imported by its digest into a new adventure. A repeated confirmation
     * gives the same identities, the installed-pack list shows the revision, and a campaign starts from it.
     */
    @Test
    void anUploadedPackIsPreviewedConfirmedOnceAndPlayed() throws Exception {
        byte[] archive = zip(fixture("fantasy-exploration"));
        JsonNode idle = get(IMPORTS, 200).json();
        assertEquals(64 * 1024 * 1024, idle.get("maximumBytes").asInt());
        assertTrue(idle.get("pending").isNull());

        JsonNode report = post(IMPORTS, ZIP, archive, 200).json();
        assertEquals("PACK", report.get("kind").asString());
        assertEquals(sha256(archive), report.get("sha256").asString());
        assertTrue(report.get("destination").isNull());
        assertTrue(report.get("blocking").isNull());
        assertEquals(report.get("warningsTotal").asInt(), report.get("warnings").size());
        JsonNode pack = report.get("packs").get(0);
        assertEquals("sample:fantasy-exploration", pack.get("id").asString());
        assertEquals("Mosslight Trail", pack.get("title").asString());
        assertEquals("MIT", pack.get("license").asString());
        assertEquals("NEW", pack.get("standing").asString());
        assertEquals(0, count("adventure_workspace"));
        assertEquals(0, count("content_revision"));
        assertEquals(report, get(IMPORTS, 200).json().get("pending"));

        String confirm = IMPORTS + "/" + report.get("importId").asString() + "/confirm";
        refused(400, "IMPORT_INPUT_INVALID", post(confirm, JSON_TYPE, json("{}"), 400));
        refused(400, "IMPORT_INPUT_INVALID", post(confirm, JSON_TYPE, json("{\"sha256\":\"short\"}"), 400));
        refused(409, "IMPORT_CHANGED", post(confirm, JSON_TYPE, digest("0".repeat(64)), 409));
        assertEquals(0, count("adventure_workspace"));
        JsonNode imported = post(confirm, JSON_TYPE, digest(sha256(archive)), 201).json();
        assertTrue(imported.get("adventureCreated").asBoolean());
        assertTrue(imported.get("packs").get(0).get("created").asBoolean());
        assertEquals(imported, post(confirm, JSON_TYPE, digest(sha256(archive)), 201).json());
        assertEquals(1, count("adventure_workspace"));
        assertEquals(1, count("content_revision"));
        assertTrue(get(IMPORTS, 200).json().get("pending").isNull());

        UUID adventure = UUID.fromString(imported.get("adventureId").asString());
        UUID revision = UUID.fromString(imported.get("packs").get(0).get("revisionId").asString());
        JsonNode installed = get("/api/v1/packs", 200).json().get("packs");
        assertEquals(1, installed.size());
        assertEquals(revision.toString(), installed.get(0).get("contentRevisionId").asString());
        assertNotNull(campaign(adventure, revision));
    }

    /** An oversize, hostile, mistyped, unproven or misaddressed upload is refused with a fixed code and writes nothing. */
    @Test
    void refusedUploadsWriteNothing() throws Exception {
        UUID foreign = workspace(STRANGER);
        var files = fixture("fantasy-exploration");
        byte[] good = zip(files);
        refused(413, "IMPORT_TOO_LARGE", send("POST", IMPORTS, ZIP, new byte[0], 64L * 1024 * 1024 + 1));
        Map<String, byte[]> hostile = new LinkedHashMap<>();
        hostile.put("PATH", zip(with(files, "../escape.json", json("{}"))));
        hostile.put("LIMIT", zip(with(files, "zeros.bin", new byte[16 * 1024 * 1024])));
        hostile.put("ARCHIVE", json("not a zip archive"));
        for (var archive : hostile.entrySet()) {
            Reply reply = post(IMPORTS, ZIP, archive.getValue(), 422);
            refused(422, "IMPORT_REFUSED", reply);
            assertEquals(archive.getKey(), reply.json().get("diagnostic").get("code").asString());
            assertTrue(get(IMPORTS, 200).json().get("pending").isNull(), archive.getKey());
        }
        refused(404, "IMPORT_DESTINATION_UNAVAILABLE", post(IMPORTS + "?destination=" + foreign, ZIP, good, 404));
        refused(400, "IMPORT_INPUT_INVALID", post(IMPORTS + "?destination=elsewhere", ZIP, good, 400));
        refused(415, "ZIP_REQUIRED", post(IMPORTS, JSON_TYPE, json("{}"), 415));
        String proof = csrf;
        csrf = null;
        refused(403, "LOCAL_ADMISSION_DENIED", post(IMPORTS, ZIP, good, 403));
        csrf = proof;
        String unknown = IMPORTS + "/" + UUID.randomUUID();
        refused(404, "IMPORT_EXPIRED", post(unknown + "/confirm", JSON_TYPE, digest(sha256(good)), 404));
        refused(404, "IMPORT_EXPIRED", post(unknown + "/discard", JSON_TYPE, json("{}"), 404));

        String held = IMPORTS + "/" + post(IMPORTS, ZIP, good, 200).json().get("importId").asString();
        refused(400, "IMPORT_INPUT_INVALID", post(held + "/discard", JSON_TYPE, json("{\"all\":true}"), 400));
        assertEquals(0, post(held + "/discard", JSON_TYPE, json("{}"), 204).body().length);
        refused(404, "IMPORT_EXPIRED", post(held + "/confirm", JSON_TYPE, digest(sha256(good)), 404));
        assertEquals(1, count("adventure_workspace"));
        assertEquals(0, count("content_revision"));
    }

    /** A downloaded bundle is the service's own archive, and uploading it elsewhere installs the same content hash. */
    @Test
    void aDownloadedBundleImportsWithTheSameHash() throws Exception {
        UUID adventure = workspace(OWNER);
        UUID revision = seal(adventure);
        String route = "/api/v1/packs/" + revision + "/bundle?adventureId=";
        Reply download = get(route + adventure, 200);
        assertEquals(ZIP, download.header("Content-Type"));
        assertEquals("attachment; filename=\"sample-fantasy-exploration-1.0.0.zip\"",
                download.header("Content-Disposition"));
        assertEquals(sha256(download.body()), download.header("X-Content-SHA256"));
        assertArrayEquals(bundles.export(OWNER, adventure, revision).archive(), download.body());

        UUID destination = workspace(OWNER);
        JsonNode report = post(IMPORTS + "?destination=" + destination, ZIP, download.body(), 200).json();
        assertEquals("BUNDLE", report.get("kind").asString());
        assertEquals(destination.toString(), report.get("destination").asString());
        JsonNode imported = post(IMPORTS + "/" + report.get("importId").asString() + "/confirm", JSON_TYPE,
                digest(download.header("X-Content-SHA256")), 201).json();
        assertFalse(imported.get("adventureCreated").asBoolean());
        assertEquals(destination.toString(), imported.get("adventureId").asString());
        assertEquals(1, jdbc.queryForObject("select count(distinct content_hash) from content_revision", Integer.class));
        assertEquals(2, count("content_revision"));

        refused(404, "EXPORT_SCOPE_UNAVAILABLE", get(route + workspace(STRANGER), 404));
        refused(404, "EXPORT_SCOPE_UNAVAILABLE", get(route + destination, 404));
        refused(400, "EXPORT_INPUT_INVALID", get(route + "elsewhere", 400));
        refused(400, "EXPORT_INPUT_INVALID", get("/api/v1/packs/" + revision + "/bundle", 400));
    }

    /** A campaign export names its audience; the player document has no canonical tables and a foreign scope is absent. */
    @Test
    void aCampaignExportNeedsANamedAudience() throws Exception {
        UUID adventure = workspace(OWNER);
        UUID campaign = campaign(adventure, seal(adventure));
        String route = "/api/v1/campaigns/" + campaign + "/export?adventureId=" + adventure;
        for (String audience : new String[] {"player", "full-owner"}) {
            Reply download = get(route + "&audience=" + audience, 200);
            JsonNode document = download.json();
            assertTrue(download.header("Content-Type").startsWith(JSON_TYPE));
            assertEquals("attachment; filename=\"playthrough-" + campaign.toString().substring(0, 8) + "-r"
                    + document.at("/campaign/stateRevision").asLong() + "-" + audience + ".json\"",
                    download.header("Content-Disposition"));
            assertEquals(sha256(download.body()), download.header("X-Content-SHA256"));
            assertEquals(audience, document.get("audience").asString());
            assertEquals(audience.equals("full-owner"), document.has("tables"));
        }
        refused(400, "EXPORT_INPUT_INVALID", get(route, 400));
        refused(400, "EXPORT_INPUT_INVALID", get(route + "&audience=FULL_OWNER", 400));
        refused(404, "EXPORT_SCOPE_UNAVAILABLE", get("/api/v1/campaigns/" + campaign + "/export?adventureId="
                + workspace(STRANGER) + "&audience=player", 404));
        refused(404, "EXPORT_SCOPE_UNAVAILABLE", get("/api/v1/campaigns/" + UUID.randomUUID() + "/export?adventureId="
                + adventure + "&audience=full-owner", 404));
    }

    /** Create a campaign from an installed revision. */
    private UUID campaign(UUID adventure, UUID revision) {
        return creation.create(OWNER, adventure, new CampaignCreationService.Request(UUID.randomUUID(), revision,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null,
                        null))).campaignId();
    }

    /** Insert an empty workspace for an owner. */
    private UUID workspace(UUID owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into adventure_workspace (id, owner_id, title, genre, source_locale, created_at, updated_at) "
                + "values (?, ?, 'Workspace', 'test', 'en', now(), now())", id, owner);
        return id;
    }

    /** Seal the fantasy fixture in a workspace. */
    private UUID seal(UUID workspace) throws Exception {
        return registry.register(workspace, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(zip(fixture("fantasy-exploration"))))).revisionId();
    }

    /** Load a mutable copy of a test fixture through real directory staging. */
    private Map<String, byte[]> fixture(String name) throws Exception {
        return new TreeMap<>(new PackStaging(PackStaging.Limits.standard()).directory(
                Path.of(getClass().getResource("/packs/" + name).toURI())).files());
    }

    /** Archive entries in their order; entry names are written as given. */
    private static byte[] zip(Map<String, byte[]> entries) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    /** A copy with one more entry. */
    private static Map<String, byte[]> with(Map<String, byte[]> entries, String name, byte[] bytes) {
        var copy = new LinkedHashMap<>(entries);
        copy.put(name, bytes);
        return copy;
    }

    /** Count rows of a fixed table name. */
    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    private static byte[] json(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** The body of a confirmation. */
    private static byte[] digest(String sha256) {
        return json("{\"sha256\":\"" + sha256 + "\"}");
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    /** Require one status and fixed code. */
    private static void refused(int status, String code, Reply reply) {
        assertEquals(status, reply.status(), reply.head());
        assertEquals(code, reply.json().get("code").asString());
    }

    private Reply get(String path, int status) throws Exception {
        Reply reply = send("GET", path, null, null, 0);
        assertEquals(status, reply.status(), path + " " + reply.head());
        return reply;
    }

    private Reply post(String path, String type, byte[] body, int status) throws Exception {
        Reply reply = send("POST", path, type, body, body.length);
        assertEquals(status, reply.status(), path + " " + reply.head());
        return reply;
    }

    /**
     * One request over a bounded loopback socket, so the Host and Origin headers stay the admitted ones. A declared length
     * beyond the body lets a test announce an oversize upload without sending it; the closed output then ends the request.
     */
    private Reply send(String method, String path, String type, byte[] body, long declared) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", httpPort)) {
            socket.setSoTimeout(30_000);
            String head = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nConnection: close\r\n"
                    + (cookie == null ? "" : "Cookie: " + cookie + "\r\n")
                    + (body == null ? "" : "Origin: http://127.0.0.1:8080\r\nContent-Type: " + type
                            + "\r\nContent-Length: " + declared + "\r\n")
                    + (body == null || csrf == null ? "" : "X-CSRF-Token: " + csrf + "\r\n") + "\r\n";
            socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
            if (body != null) {
                socket.getOutputStream().write(body);
                if (declared > body.length) {
                    socket.shutdownOutput();
                }
            }
            byte[] raw = socket.getInputStream().readAllBytes();
            int split = new String(raw, StandardCharsets.ISO_8859_1).indexOf("\r\n\r\n");
            String replyHead = new String(raw, 0, split, StandardCharsets.ISO_8859_1);
            byte[] replyBody = Arrays.copyOfRange(raw, split + 4, raw.length);
            return new Reply(Integer.parseInt(replyHead.substring(9, 12)), replyHead,
                    replyHead.toLowerCase().contains("transfer-encoding: chunked") ? dechunk(replyBody) : replyBody);
        }
    }

    /** Remove HTTP chunk framing from a complete body. */
    private static byte[] dechunk(byte[] framed) {
        var out = new ByteArrayOutputStream();
        int offset = 0;
        while (true) {
            int end = offset;
            while (framed[end] != '\r') {
                end++;
            }
            int length = Integer.parseInt(new String(framed, offset, end - offset, StandardCharsets.US_ASCII), 16);
            if (length == 0) {
                return out.toByteArray();
            }
            out.write(framed, end + 2, length);
            offset = end + 2 + length + 2;
        }
    }

    /** One complete reply. */
    private record Reply(int status, String head, byte[] body) {
        /** @return the first value of a header, or null */
        String header(String name) {
            return head.lines().filter(line -> line.regionMatches(true, 0, name + ":", 0, name.length() + 1))
                    .map(line -> line.substring(name.length() + 1).strip()).findFirst().orElse(null);
        }

        /** @return the body as JSON */
        JsonNode json() {
            return JSON.readTree(body);
        }
    }
}
