package org.rpgengine.encounters;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.OperationStatus;
import org.rpgengine.commands.RulePackFixture;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.preparation.PlanContentCatalogs;
import org.rpgengine.preparation.PlanningSnapshotService;
import org.rpgengine.preparation.PreparationJobService;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The preparation route over the real servlet stack and PostgreSQL (P13.2-C.6): the fixed shape of every state, what a ready
 * fight may show, and the refusals of a scope or a body. Preparation is on and its worker thread off, so each test runs the
 * queued job itself; no runtime is configured, so a preparation ends in the authored {@code close-rush} of
 * {@link EncounterPack}. How a preparation is made is proven by {@code EncounterPlanningTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"engine.http.owner-id=00000000-0000-0000-0000-000000001326", "engine.encounters.enabled=true",
            "engine.encounters.worker.enabled=false"})
class EncounterPlanHttpTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000001326");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @LocalServerPort private int port;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private CommandExecutionService executions;
    @Autowired private EncounterPlanning planning;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private PlanContentCatalogs authors;
    @Autowired private PreparationJobService jobs;
    @Autowired private PlanningSnapshotService snapshots;
    @Autowired private NarrationTaskPort runtime;
    @Autowired private InferenceScheduler scheduler;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private String cookie;
    private String csrf;

    /** Construct the injected fixture; unavailable infrastructure fails context startup. */
    EncounterPlanHttpTest() { }

    /** Create a campaign on the encounter pack for the configured owner and open a browser session. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        adventure = workspace(OWNER);
        var created = campaign(OWNER, adventure);
        campaign = created.campaignId();
        player = created.actorId();
        cookie = "";
        csrf = "";
        var session = send("GET", "/api/v1/session", null);
        cookie = session.head().lines().filter(line -> line.toLowerCase(Locale.ROOT).startsWith("set-cookie:"))
                .findFirst().orElseThrow().substring("set-cookie:".length()).strip().split(";", 2)[0];
        csrf = JSON.readTree(session.body()).get("csrfToken").asString();
    }

    /** Remove disposable test rows, preserving production constraints and triggers; stored plans refuse deletion. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate encounter_plan");
        RulePackFixture.clear(jdbc);
    }

    /** Reading asks for nothing. Asking is answered at once with 202, and asking again finds the same preparation. */
    @Test
    void askingIsAnsweredBeforeTheWorkIsDone() throws Exception {
        assertEquals(expected(0, "enabled", "none"), read());
        assertEquals(0, count("ai_job"), "a read asks for nothing");

        for (String body : List.of("", "{}", " { } ")) {
            assertEquals(expected(0, "enabled", "preparing"), JSON.readTree(answered(202, ask(body))));
        }
        assertEquals(1, count("ai_job"));
        assertEquals(expected(0, "enabled", "preparing"), read());
    }

    /**
     * A ready fight is shown as the authored offer of the same template, without opening targets, and nothing says how the
     * preparation ended. Any later commit takes it away.
     */
    @Test
    void aReadyFightShowsOnlyWhatAnOfferShows() throws Exception {
        answered(202, ask("{}"));
        assertEquals(EncounterPlanning.Processed.Outcome.STORED, planning.processNext(UUID.randomUUID()).orElseThrow()
                .outcome());
        assertEquals("AUTHORED|PROVIDER_UNAVAILABLE", jdbc.queryForObject("select outcome || '|' || cause from encounter_plan",
                String.class), "the case proves something only when there is a cause to hide");

        String reply = answered(200, send("GET", path(adventure, campaign), null));
        JsonNode body = JSON.readTree(reply);
        assertEquals(List.of("scope", "capability", "state", "planId", "offer"), names(body));
        assertEquals(expected(0, "enabled", "ready").get("scope"), body.get("scope"));
        assertEquals("enabled|ready", body.get("capability").asString() + "|" + body.get("state").asString());
        assertEquals(jdbc.queryForObject("select id::text from encounter_plan", String.class), body.get("planId").asString());

        JsonNode offer = body.get("offer");
        JsonNode authored = authoredOffer("close-rush");
        assertEquals(names(authored), names(offer));
        assertEquals("[\"dummy\"]", authored.get("openingTargets").toString());
        assertEquals("[]", offer.get("openingTargets").toString(), "a plan and an opening strike exclude each other");
        for (String name : names(offer)) {
            if (!name.equals("openingTargets")) {
                assertEquals(authored.get(name), offer.get(name), name);
            }
        }
        String lower = reply.toLowerCase(Locale.ROOT);
        for (String word : List.of("cause", "detail", "unavailable", "authored", "proposed", "runtime", "provider", "threat",
                "difficulty", "standard", "health", "guard", "resistance", "hash", "job")) {
            assertFalse(lower.contains(word), word + " in " + reply);
        }
        assertEquals(reply, answered(200, ask("{}")), "a ready preparation is not asked for again");
        assertEquals(1, count("ai_job"));

        var wait = new TypedCommand.Wait(60);
        var execution = executions.execute(OWNER, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), 0, wait.type(), wait.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status());
        assertEquals(expected(1, "enabled", "none"), read());
    }

    /** A cancelled preparation and a player no fight suits are states with status 200, not errors. */
    @Test
    void anEndWithoutAFightIsAState() throws Exception {
        answered(202, ask("{}"));
        jobs.requestCancel(campaign, jdbc.queryForObject("select id from ai_job", UUID.class));
        assertEquals(expected(0, "enabled", "failed"), read());

        jdbc.update("update actor_resource set current_value = 0, row_version = row_version + 1 where campaign_id = ? "
                + "and actor_id = ? and resource_key = 'vigor'", campaign, player);
        assertEquals(expected(0, "enabled", "no-encounter"), JSON.readTree(answered(200, ask("{}"))));
        assertEquals(1, count("ai_job"));
    }

    /** With preparation off an ask is a read that says so, and nothing is queued. */
    @Test
    void switchedOffAnAskOnlyReads() {
        var off = new EncounterPlanController(new EncounterPlanning(jdbc, manager, catalogs, authors, jobs, snapshots, runtime,
                new ContractRunner(scheduler, Clock.systemUTC()), EncounterPlanSettings.defaults()));
        var request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, OWNER);
        request.setContent("{}".getBytes(StandardCharsets.UTF_8));
        var asked = off.ask(request, campaign.toString(), adventure.toString());
        assertEquals(200, asked.getStatusCode().value());
        assertEquals(expected(0, "disabled", "none"), JSON.readTree(JSON.writeValueAsString(asked.getBody())));
        assertEquals(asked.getBody(), off.read(request, campaign.toString(), adventure.toString()).getBody());
        assertEquals(0, count("ai_job"));
        assertEquals(403, off.ask(new MockHttpServletRequest(), campaign.toString(), adventure.toString()).getStatusCode()
                .value());
    }

    /** Unknown, mismatched and foreign scopes are one answer for both methods; a session and its proof are required. */
    @Test
    void otherScopesAreRefused() throws Exception {
        UUID stranger = new TransactionTemplate(manager).execute(status -> {
            var profile = OwnerProfile.create("Other", Instant.now());
            entities.persist(profile);
            return profile.getId();
        });
        UUID foreign = workspace(stranger);
        for (String path : List.of(path(adventure, UUID.randomUUID()), path(UUID.randomUUID(), campaign),
                path(foreign, campaign), path(foreign, campaign(stranger, foreign).campaignId()))) {
            refused(404, "CAMPAIGN_SCOPE_UNAVAILABLE", send("GET", path, null));
            refused(404, "CAMPAIGN_SCOPE_UNAVAILABLE", send("POST", path, "{}"));
        }
        for (String path : List.of("/api/v1/campaigns/not-a-uuid/encounter/plan?adventureId=" + adventure,
                "/api/v1/campaigns/" + campaign + "/encounter/plan", "/api/v1/campaigns/" + campaign
                + "/encounter/plan?adventureId=x")) {
            refused(400, "CAMPAIGN_READ_INPUT_INVALID", send("GET", path, null));
            refused(400, "CAMPAIGN_READ_INPUT_INVALID", send("POST", path, "{}"));
        }
        csrf = "wrong";
        assertEquals(403, ask("{}").status());
        cookie = "";
        assertEquals(403, send("GET", path(adventure, campaign), null).status());
        assertEquals(0, count("ai_job"));
    }

    /** An ask carries nothing: any member, another JSON value, broken JSON or a larger body is refused before the service. */
    @Test
    void otherBodiesAreRefused() throws Exception {
        for (String body : List.of(" ", "[]", "null", "0", "\"\"", "{\"templateId\":\"close-rush\"}",
                "{\"difficulty\":\"severe\"}", "{", "{}{}", "ask")) {
            refused(400, "CAMPAIGN_READ_INPUT_INVALID", ask(body));
        }
        refused(413, "COMMAND_BODY_TOO_LARGE", ask("{}" + " ".repeat(EncounterPlanController.MAX_BYTES)));
        assertEquals(0, count("ai_job"));
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private UUID workspace(UUID owner) {
        return new TransactionTemplate(manager).execute(status -> {
            var workspace = AdventureWorkspace.create(owner, "Fights", "fights", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            return workspace.getId();
        });
    }

    /** A new campaign on the encounter pack; the surveyor starts at the trailhead with full Health. */
    private CampaignCreationService.CreatedCampaign campaign(UUID owner, UUID workspace) throws Exception {
        UUID content = registry.register(workspace, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(EncounterPack.files())))).revisionId();
        return creation.create(owner, workspace, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
    }

    /** The whole reply of a state without a fight. */
    private JsonNode expected(long revision, String capability, String state) {
        return JSON.readTree("{\"scope\":{\"adventureId\":\"" + adventure + "\",\"campaignId\":\"" + campaign
                + "\",\"stateRevision\":" + revision + "},\"capability\":\"" + capability + "\",\"state\":\"" + state
                + "\",\"planId\":null,\"offer\":null}");
    }

    /** The offer of one template in the combat projection. */
    private JsonNode authoredOffer(String template) throws Exception {
        var projection = JSON.readTree(answered(200, send("GET", "/api/v1/campaigns/" + campaign + "/encounter?adventureId="
                + adventure, null)));
        for (JsonNode offer : projection.get("offers")) {
            if (offer.get("templateId").asString().equals(template)) {
                return offer;
            }
        }
        throw new AssertionError(template + " is not offered in " + projection);
    }

    private static String path(UUID adventure, UUID campaign) {
        return "/api/v1/campaigns/" + campaign + "/encounter/plan?adventureId=" + adventure;
    }

    private JsonNode read() throws Exception {
        return JSON.readTree(answered(200, send("GET", path(adventure, campaign), null)));
    }

    private Reply ask(String body) throws Exception {
        return send("POST", path(adventure, campaign), body);
    }

    private static String answered(int status, Reply reply) {
        assertEquals(status, reply.status(), reply.body());
        assertTrue(reply.head().toLowerCase(Locale.ROOT).contains("cache-control: no-store"), reply.head());
        return reply.body();
    }

    private static void refused(int status, String code, Reply reply) {
        assertEquals(status, reply.status(), reply.body());
        assertEquals("{\"code\":\"" + code + "\"}", reply.body());
    }

    private static List<String> names(JsonNode node) {
        return List.copyOf(node.propertyNames());
    }

    private long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    /** One request over a bounded loopback socket, so the Host and Origin headers stay the admitted ones. */
    private Reply send(String method, String path, String body) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10_000);
            byte[] content = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            String head = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nConnection: close\r\n"
                    + "Accept: application/json\r\n" + (cookie.isEmpty() ? "" : "Cookie: " + cookie + "\r\n")
                    + (body == null ? "" : "Origin: http://127.0.0.1:8080\r\nX-CSRF-Token: " + csrf + "\r\n"
                            + "Content-Type: application/json\r\nContent-Length: " + content.length + "\r\n") + "\r\n";
            socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(content);
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            String[] parts = response.split("\r\n\r\n", 2);
            String text = parts.length > 1 ? parts[1] : "";
            if (parts[0].toLowerCase(Locale.ROOT).contains("transfer-encoding: chunked")) {
                text = joined(text);
            }
            // Chunk sizes count bytes, so the text is decoded as UTF-8 only after the chunks are joined.
            return new Reply(Integer.parseInt(parts[0].split(" ", 3)[1]), parts[0],
                    new String(text.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
        }
    }

    /** Remove HTTP chunk framing from a complete body with one character per byte. */
    private static String joined(String framed) {
        var text = new StringBuilder();
        int offset = 0;
        while (offset < framed.length()) {
            int end = framed.indexOf("\r\n", offset);
            int length = Integer.parseInt(framed.substring(offset, end), 16);
            if (length == 0) {
                break;
            }
            text.append(framed, end + 2, end + 2 + length);
            offset = end + 2 + length + 2;
        }
        return text.toString();
    }

    /** Detached HTTP status, raw headers and body. */
    private record Reply(int status, String head, String body) { }
}
