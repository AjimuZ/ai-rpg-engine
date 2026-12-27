package org.rpgengine.commands;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import jakarta.persistence.EntityManager;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.characters.Actor;
import org.rpgengine.characters.ActorKind;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Test fixture: a campaign whose root pack covers every exploration rule, created through the production staging, sealing and
 * creation services. It is public because suites of other packages exercise the same rules through their own entry points.
 *
 * <p>The player stands at {@code trailhead}. An open link leads to {@code grove} in thirty minutes, a blocked one to
 * {@code ridge} and one to the secret {@code cellar}; {@code tower} has no link. Beside the player stand the public
 * {@code warden} and the secret {@code lurker}. The player has learned every ability except {@code ward}:
 * {@code steady} (self), {@code focus} (single, 3 vigor), {@code surge} (needs a skill rank the player lacks),
 * {@code rally} (needs {@code ward}), {@code volley} (multiple, 9 vigor, one more than the player has), {@code quake}
 * (area) and, from the dependency {@code test:dep}, {@code steady} and {@code mend}, whose cost belongs to that pack's
 * own vocabulary.
 */
public final class RulePackFixture {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final PackRegistry registry;
    private final CampaignCreationService creation;
    private final EntityManager entities;
    private final PlatformTransactionManager manager;

    /**
     * Bind the services of the running test context.
     *
     * @param registry pack registration
     * @param creation campaign creation
     * @param entities entity access for rows without a service
     * @param manager transactions of those rows
     */
    public RulePackFixture(PackRegistry registry, CampaignCreationService creation, EntityManager entities,
            PlatformTransactionManager manager) {
        this.registry = registry;
        this.creation = creation;
        this.entities = entities;
        this.manager = manager;
    }

    /** Identities of one created campaign; {@code revision} is the sealed root pack. */
    public record World(UUID owner, UUID adventure, UUID revision, UUID campaign, UUID player, UUID warden, UUID lurker) { }

    /**
     * {@link #create(UUID)} for a new owner.
     *
     * @return the new identities
     * @throws Exception if the bundled fixture cannot be read or a service refuses it
     */
    public World create() throws Exception {
        return create(Objects.requireNonNull(new TransactionTemplate(manager).execute(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            return profile.getId();
        })));
    }

    /**
     * Register the dependency and root packs through real staging and sealing, create one campaign
     * through the production creation service, which places the public and the secret NPC beside the player.
     *
     * @param owner an existing owner profile, such as the one an HTTP suite configures
     * @return the new identities
     * @throws Exception if the bundled fixture cannot be read or a service refuses it
     */
    public World create(UUID owner) throws Exception {
        return create(owner, files -> { });
    }

    /**
     * {@link #create(UUID)} with a root pack the suite has changed.
     *
     * @param owner an existing owner profile
     * @param change edits the files of the root pack, by path, before they are staged and sealed; the player, the warden and
     *        the lurker must stay
     * @return the new identities
     * @throws Exception if the bundled fixture cannot be read or a service refuses it
     */
    public World create(UUID owner, Consumer<Map<String, byte[]>> change) throws Exception {
        UUID[] scope = {owner, null};
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var workspace = AdventureWorkspace.create(owner, "Rules", "rules", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            scope[1] = workspace.getId();
        });
        var bundled = new TreeMap<>(new PackStaging(PackStaging.Limits.standard()).directory(
                Path.of(RulePackFixture.class.getResource("/packs/fantasy-exploration").toURI())).files());
        var dependency = register(scope[1], dependencyPack(bundled), "test:dep", List.of());
        var root = rootPack(bundled);
        change.accept(root);
        UUID revision = register(scope[1], root, "test:rules", List.of(pin(dependency))).revisionId();
        var created = creation.create(scope[0], scope[1], request(revision));
        return new World(scope[0], scope[1], revision, created.campaignId(), created.actorId(),
                placed(created.campaignId(), "warden"), placed(created.campaignId(), "lurker"));
    }

    /**
     * Remove every row these suites can create, preserving production constraints and triggers.
     *
     * @param jdbc access to the disposable test database
     */
    public static void clear(JdbcTemplate jdbc) {
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, memory_summary_job, actor_episode, actor_life_change, relationship_change, faction_clock_change, learned_recipe, canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, narration_publication, presentation_event, presentation_job, campaign_stream_message, campaign_stream_head, campaign_known_fact, campaign_known_quest, campaign_creation, character_state, item_instance, "
                + "learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, quest_plan_artifact, ai_job_attempt, "
                + "ai_job, planning_snapshot, query_epoch, campaign_mutation_lease, operation_random_draw, "
                + "campaign_random_seed, canonical_outbox, campaign_checkpoint, reward_settlement, campaign_event, "
                + "operation_journal, actor_resource, actor, presentation_campaign_settings, campaign, "
                + "content_revision_report, content_revision_file, content_revision, adventure_workspace, "
                + "identity_owner_profile");
    }

    /** @return the actor creation made from an NPC definition */
    private UUID placed(UUID campaignId, String definition) {
        return entities.createQuery("select a.id from Actor a where a.campaignId = :campaign and a.definitionId = :definition",
                UUID.class).setParameter("campaign", campaignId).setParameter("definition", definition).getSingleResult();
    }

    /** Persist one more campaign NPC, beside those creation placed, with an optional authored origin at a location. */
    public UUID npc(UUID campaignId, String definition, String name, String location) {
        return Objects.requireNonNull(new TransactionTemplate(manager).execute(status -> {
            var actor = Actor.create(campaignId, ActorKind.NPC, definition, name, location, 0, Instant.now());
            entities.persist(actor);
            return actor.getId();
        }));
    }

    /** Preset creation request; every call creates an independent campaign in the same adventure. */
    public static CampaignCreationService.Request request(UUID content) {
        return new CampaignCreationService.Request(UUID.randomUUID(), content, "Campaign", SupportedLocale.EN,
                new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null));
    }

    /** Dependency pack: the fixture plus a costed ability whose "vigor" belongs to this pack's own rules. */
    private static Map<String, byte[]> dependencyPack(Map<String, byte[]> fixture) {
        var files = new TreeMap<>(fixture);
        var abilities = definitions(files, "abilities.json");
        abilities.add(ability("mend", "self", 1, Map.of(), List.of(), 1));
        put(files, "abilities.json", abilities);
        var rules = definitions(files, "rules.json");
        rules.add(restRule("dep-breath"));
        put(files, "rules.json", rules);
        return files;
    }

    /** A rest rule restoring vigor; both packs declare their own, so the unqualified key means two different things. */
    private static Map<String, Object> restRule(String policy) {
        return Map.of("id", "rules.rest", "kind", "rule", "data", Map.of("ruleType", "rest", "policies", List.of(
                Map.of("id", policy, "name", "Rest", "minutes", 10,
                        "restores", List.of(Map.of("resource", "vigor", "amount", 2))))));
    }

    /**
     * Root pack: open, blocked and secret links plus an unlinked location; public and secret NPC
     * origins; and abilities covering every rule. The creation profile grants all abilities except
     * {@code ward}, including two from the dependency.
     */
    private static Map<String, byte[]> rootPack(Map<String, byte[]> fixture) {
        var files = new TreeMap<>(fixture);
        put(files, "locations.json", List.of(
                location("trailhead", null, journey("grove", 30), link("ridge", false), link("cellar", true)),
                location("grove", null, link("trailhead", true)),
                location("ridge", null, link("trailhead", true)),
                location("cellar", "secret", link("trailhead", true)),
                location("tower", null)));
        put(files, "npcs.json", List.of(npcDefinition("warden", "Warden", "Trail keeper", null),
                npcDefinition("lurker", "Lurker", "Hidden watcher", "secret")));
        var abilities = definitions(files, "abilities.json");
        abilities.add(ability("focus", "single", 1, Map.of("fieldwork", 1), List.of("steady"), 3));
        abilities.add(ability("surge", "self", 1, Map.of("fieldwork", 3), List.of(), 0));
        abilities.add(ability("ward", "self", 1, Map.of(), List.of(), 0));
        abilities.add(ability("rally", "self", 1, Map.of(), List.of("ward"), 0));
        abilities.add(ability("volley", "multiple", 2, Map.of(), List.of(), 9));
        abilities.add(ability("quake", "area", 1, Map.of(), List.of(), 0));
        put(files, "abilities.json", abilities);
        var rules = definitions(files, "rules.json");
        rules.add(restRule("breath"));
        put(files, "rules.json", rules);
        var creationProfiles = definitions(files, "creation.json");
        @SuppressWarnings("unchecked")
        var data = (Map<String, Object>) creationProfiles.getFirst().get("data");
        data.put("startingAbilities", List.of("steady", "focus", "surge", "rally", "volley", "quake",
                "test:dep#mend", "test:dep#steady"));
        put(files, "creation.json", creationProfiles);
        var manifest = document(files, "adventure.json");
        @SuppressWarnings("unchecked")
        var listed = new java.util.ArrayList<>((List<Object>) manifest.get("files"));
        listed.add(Map.of("path", "npcs.json", "category", "npcs"));
        manifest.put("files", listed);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        return files;
    }

    /** One authored location with an optional knowledge visibility and ordered links. */
    @SafeVarargs
    private static Map<String, Object> location(String id, String knowledge, Map<String, Object>... links) {
        var data = new LinkedHashMap<String, Object>(Map.of("name", "Place " + id, "description", "Fixture " + id,
                "links", List.of(links)));
        if (knowledge != null) {
            data.put("knowledge", knowledge);
        }
        return Map.of("id", id, "kind", "location", "data", data);
    }

    /** One authored link with explicit accessibility. */
    private static Map<String, Object> link(String to, boolean accessible) {
        return Map.of("to", to, "accessible", accessible);
    }

    /** One accessible authored link whose move takes in-world minutes. */
    private static Map<String, Object> journey(String to, int minutes) {
        return Map.of("to", to, "accessible", true, "minutes", minutes);
    }

    /** One authored NPC standing at the entry location, optionally secret. */
    private static Map<String, Object> npcDefinition(String id, String name, String role, String knowledge) {
        var data = new LinkedHashMap<String, Object>(Map.of("name", name, "role", role, "location", "trailhead"));
        if (knowledge != null) {
            data.put("knowledge", knowledge);
        }
        return Map.of("id", id, "kind", "npc", "data", data);
    }

    /** One ability contract with prerequisites, an optional vigor cost and a target policy. */
    private static Map<String, Object> ability(String id, String policy, int maxTargets, Map<String, Integer> skills,
            List<String> abilities, int vigorCost) {
        var data = new LinkedHashMap<String, Object>();
        data.put("name", "Ability " + id);
        data.put("description", "Fixture ability " + id);
        data.put("prerequisites", Map.of("skills", skills.entrySet().stream()
                .map(need -> Map.of("skill", need.getKey(), "rank", need.getValue())).toList(), "abilities", abilities));
        data.put("costs", vigorCost == 0 ? List.of() : List.of(Map.of("resource", "vigor", "amount", vigorCost)));
        data.put("target", Map.of("policy", policy, "maxTargets", maxTargets));
        data.put("effects", List.of(Map.of("type", "modifyResource", "resource", "vigor", "amount", 1)));
        return Map.of("id", id, "kind", "ability", "data", data);
    }

    /** Return a mutable copy of a definition file's entries; malformed fixture input fails setup. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> definitions(Map<String, byte[]> files, String path) {
        return new java.util.ArrayList<>((List<Map<String, Object>>) document(files, path).get("definitions"));
    }

    /** Replace one definition file with exactly these entries. */
    private static void put(Map<String, byte[]> files, String path, List<Map<String, Object>> definitions) {
        files.put(path, JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", definitions)));
    }

    /** Parse one fixture JSON object for controlled mutations. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> document(Map<String, byte[]> files, String path) {
        return JSON.readValue(files.get(path), Map.class);
    }

    /** Preserve a dependency's exact registered coordinates in a manifest declaration. */
    private static Map<String, Object> pin(PackRegistry.Registration registration) {
        var pack = registration.pack();
        return Map.of("id", pack.packId(), "version", pack.packVersion(), "hash", pack.contentHash());
    }

    /**
     * Register a fixture variant through real ZIP staging and sealing, without bypassing any database
     * protection. Uncompressed entries keep archive ratio limits irrelevant to these small files.
     */
    private PackRegistry.Registration register(UUID adventure, Map<String, byte[]> original, String id,
            List<Map<String, Object>> dependencies) throws Exception {
        var files = new TreeMap<>(original);
        var manifest = document(files, "adventure.json");
        manifest.put("id", id);
        manifest.put("version", "1.0.0");
        manifest.put("dependencies", dependencies);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.setLevel(0);
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(output.toByteArray())));
    }
}
