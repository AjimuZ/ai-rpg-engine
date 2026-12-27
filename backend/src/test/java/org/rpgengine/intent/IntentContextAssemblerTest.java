package org.rpgengine.intent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.RulePackFixture;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.inference.contract.IntentContext;
import org.rpgengine.inference.contract.IntentContract;
import org.rpgengine.inference.contract.IntentKind;
import org.rpgengine.inference.contract.KnownActor;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.intent.IntentContextAssembler.Assembly;
import org.rpgengine.intent.IntentContextAssembler.Narrowed;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an interpretation is told, over PostgreSQL: the listed options under short names, the language, the story read last, a chosen
 * reading, the bounds, and nothing the player does not know. What becomes of an interpretation is proven by
 * {@code FreeTextActionsTest}.
 */
@SpringBootTest
class IntentContextAssemblerTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String WORDS = "I walk to the grove.";
    private static final String SECRET = "The warden buried the seal under the trail shelter.";
    private static final String PLOT = "The lurker follows every traveller to the grove.";
    @Autowired private IntentContextAssembler assembler;
    @Autowired private ActionReader reader;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private RulePackFixture fixture;
    private RulePackFixture.World world;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    IntentContextAssemblerTest() { }

    /** Build the campaign of {@link RulePackFixture}, with terminology for the grove. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        UUID owner = UUID.randomUUID();
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", owner);
        fixture = new RulePackFixture(registry, creation, entities, manager);
        world = fixture.create(owner, IntentContextAssemblerTest::withTerm);
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /** Every listed option is there with its public name, usable abilities first, and a proposal gets the real identities back. */
    @Test
    void theContextHoldsTheListedOptionsUnderShortNames() {
        var ready = ready(world.campaign(), WORDS, null);
        var context = ready.context();
        assertEquals(WORDS, context.playerText());
        assertEquals(world.player(), context.actorId());
        assertEquals(Set.of(IntentKind.values()), context.allowedKinds());
        assertEquals(List.of(new IntentContext.Destination("d1", "Lantern Grove")), context.destinations());
        assertEquals(List.of(new KnownActor(world.warden(), "Warden")), context.recipients());
        assertEquals(14_400, context.maxWaitSeconds());
        assertEquals(List.of(new PublicFact("place", "You are at: Mosslight Trailhead.")), context.facts());
        assertEquals(List.of("grove.name"), context.glossary().stream().map(term -> term.termId()).toList());

        var abilities = ready.aliases().abilities();
        assertEquals(Set.of("steady", "focus", "surge", "rally", "volley", "test:dep#mend", "test:dep#steady"),
                Set.copyOf(abilities.values()), "an area has no target to name, and an unlearned ability is not listed");
        assertEquals(Set.of("steady", "focus", "test:dep#steady"),
                Set.of(abilities.get("a1"), abilities.get("a2"), abilities.get("a3")));
        var everybody = List.of(new KnownActor(world.player(), "Player"), new KnownActor(world.warden(), "Warden"));
        assertEquals(new IntentContext.AbilityOption(alias(ready, "focus"), "Ability focus", 1, everybody), option(ready, "focus"));
        assertEquals(new IntentContext.AbilityOption(alias(ready, "volley"), "Ability volley", 2, everybody), option(ready, "volley"));
        assertEquals(new IntentContext.AbilityOption(alias(ready, "test:dep#steady"), "steady", 0, List.of()),
                option(ready, "test:dep#steady"), "a dependency's definition has no public name here");

        assertEquals(new TypedCommand.Move("grove"), ready.aliases().restore(new TypedCommand.Move("d1")));
        assertEquals(new TypedCommand.UseAbility("test:dep#steady", List.of()),
                ready.aliases().restore(new TypedCommand.UseAbility(alias(ready, "test:dep#steady"), List.of())));
        for (var unchanged : List.of(new TypedCommand.Wait(60), new TypedCommand.Speak(world.warden(), "Hello."))) {
            assertEquals(unchanged, ready.aliases().restore(unchanged));
        }
        assertThrows(IllegalStateException.class, () -> ready.aliases().restore(new TypedCommand.Move("grove")));
        assertThrows(IllegalStateException.class, () -> ready.aliases().restore(new TypedCommand.AcceptQuest("survey")));
    }

    /** The task belongs to exactly the state it was built from, and each request is a task of its own. */
    @Test
    void theContextIsBoundToItsState() {
        jdbc.update("update presentation_campaign_settings set narrative_locale = 'it', locale_revision = 3, glossary_revision = 2, "
                + "row_version = row_version + 1 where campaign_id = ?", world.campaign());
        var binding = ready(world.campaign(), WORDS, null).context().binding();
        assertEquals(world.adventure(), binding.adventureId());
        assertEquals(world.campaign(), binding.campaignId());
        assertEquals(0, binding.baseRevision());
        assertEquals(jdbc.queryForObject("select recovery_generation from campaign where id = ?", Long.class, world.campaign()),
                binding.campaignGeneration());
        assertEquals(jdbc.queryForObject("select content_hash from content_revision where id = ?", String.class, world.revision()),
                binding.packHash());
        assertTrue(binding.presentationCurrent(SupportedLocale.IT, 3, 2));
        assertNotEquals(binding.taskId(), ready(world.campaign(), WORDS, null).context().binding().taskId());
    }

    /** Nothing concealed, blocked or unreachable is rendered, and neither is a definition's qualified identity. */
    @Test
    void nothingUnknownIsRendered() {
        String rendered = rendered(ready(world.campaign(), WORDS, null));
        for (String hidden : List.of("ridge", "cellar", "tower", "urker", world.lurker().toString(), "quake", "test:dep")) {
            assertFalse(rendered.contains(hidden), hidden);
        }
        assertTrue(rendered.contains(WORDS) && rendered.contains("Lantern Grove"), rendered);
    }

    /** Names, the place and the terminology follow the campaign's language; a name without a translation stays as written. */
    @Test
    void theContextUsesTheCampaignsLanguage() {
        UUID italian = creation.create(world.owner(), world.adventure(), new CampaignCreationService.Request(UUID.randomUUID(),
                world.revision(), "Campagna", SupportedLocale.IT,
                new CharacterChoices("Aria", "surveyor", Map.of(), Map.of(), null, null))).campaignId();
        var ready = ready(italian, "Vado al boschetto", null);
        assertEquals(List.of(new IntentContext.Destination("d1", "Boschetto delle lanterne")), ready.context().destinations());
        assertEquals(List.of(new PublicFact("place", "Ti trovi a: Inizio del sentiero di Mosslight.")), ready.context().facts());
        assertEquals("Riprendere fiato", option(ready, "steady").name());
        assertEquals("Ability focus", option(ready, "focus").name());
        var term = ready.context().glossary().getFirst();
        assertEquals("Boschetto delle lanterne", term.rendering());
        assertEquals(List.of("Lantern Grove"), term.avoidForms());
        assertTrue(rendered(ready).contains("Italian"));
    }

    /** The story read last comes along in its order, with a speaker under the name the player uses. */
    @Test
    void theStoryReadLastIsPartOfTheContext() {
        execute(0, new TypedCommand.Wait(60));
        assertEquals(1, ready(world.campaign(), WORDS, null).context().facts().size(), "nothing was told yet");
        publish(List.of(passage(null, "The flowers turn toward you."), passage(world.warden(), "Mind the stone.\n" + "x".repeat(1200))));
        var facts = ready(world.campaign(), WORDS, null).context().facts();
        assertEquals(List.of("place", "story.1", "story.2"), facts.stream().map(PublicFact::id).toList());
        assertEquals("The flowers turn toward you.", facts.get(1).text());
        assertTrue(facts.get(2).text().startsWith("Warden: Mind the stone.\nxxx"));
        assertEquals(PublicFact.MAX_TEXT, facts.get(2).text().length());
    }

    /** Typed words do not go on from a story that told something of a romance while the player has romance turned off (ADR 0108). */
    @Test
    void aRomanceThatIsTurnedOffIsNotPartOfTheContext() {
        execute(0, new TypedCommand.Wait(60));
        publish(List.of(passage(null, "The two say that they like each other.")));
        assertEquals(2, ready(world.campaign(), WORDS, null).context().facts().size());
        // Nobody in this pack can be interested, so the event is written beside the one of the command.
        assertEquals(1, jdbc.update("insert into campaign_event (id, campaign_id, sequence, operation_id, actor_id, correlation_id, "
                + "event_type, event_version, state_revision, world_time_seconds, ruleset_hash, visibility, payload_schema_version, "
                + "payload, created_at) select gen_random_uuid(), campaign_id, 100000, operation_id, actor_id, correlation_id, "
                + "'ROMANCE_ANSWERED', 1, state_revision, world_time_seconds, ruleset_hash, 'PUBLIC', payload_schema_version, "
                + "'{}'::jsonb, created_at from campaign_event where campaign_id = ? and event_type = 'TIME_PASSED'",
                world.campaign()));
        var without = ready(world.campaign(), WORDS, null).context();
        assertEquals(List.of("place"), without.facts().stream().map(PublicFact::id).toList());
        jdbc.update("insert into campaign_romance (campaign_id, enabled, adult_confirmed, farthest, reserved) values (?, true, true, "
                + "'COMMITTED', false)", world.campaign());
        var with = ready(world.campaign(), WORDS, null).context();
        assertEquals(List.of("place", "story.1"), with.facts().stream().map(PublicFact::id).toList());
        assertNotEquals(without.binding().policyHash(), with.binding().policyHash(), "both would share one conversation");
    }

    /** A chosen reading leaves only what it names, and says what was asked. */
    @Test
    void aChosenReadingLeavesOnlyWhatItNames() {
        var focus = ready(world.campaign(), "I help her", new Narrowed(IntentKind.USE_ABILITY, Set.of(), Set.of("focus"),
                Set.of(world.warden()), "Whom do you help?", "The warden")).context();
        assertEquals(Set.of(IntentKind.USE_ABILITY), focus.allowedKinds());
        assertTrue(focus.destinations().isEmpty() && focus.recipients().isEmpty());
        assertEquals(List.of(new IntentContext.AbilityOption("a1", "Ability focus", 1,
                List.of(new KnownActor(world.warden(), "Warden")))), focus.abilities());
        assertEquals(new PublicFact("clarification", "The player was asked: Whom do you help? The player chose: The warden"),
                focus.facts().getLast());

        var open = ready(world.campaign(), WORDS, reading(IntentKind.MOVE, Set.of())).context();
        assertEquals(Set.of(IntentKind.MOVE), open.allowedKinds());
        assertEquals(1, open.destinations().size(), "a reading that names nothing leaves every place");
        assertEquals(Set.of(IntentKind.WAIT), ready(world.campaign(), WORDS, reading(IntentKind.WAIT, Set.of())).context()
                .allowedKinds());
        assertEquals(new Assembly.Nothing(), assemble(world.campaign(), WORDS, reading(IntentKind.MOVE, Set.of("ridge"))));
    }

    /** A crowd is cut to what the contract accepts; the player stays a possible target. */
    @Test
    void aCrowdStaysWithinTheBounds() {
        IntStream.range(0, 40).forEach(guest -> fixture.npc(world.campaign(), null, "Guest " + guest, "trailhead"));
        var ready = ready(world.campaign(), WORDS, null);
        assertEquals(IntentContext.MAX_OPTIONS, ready.context().recipients().size());
        var targets = option(ready, "focus").targets();
        assertEquals(IntentContext.MAX_OPTIONS, targets.size());
        assertEquals(world.player(), targets.getFirst().actorId());
        assertFalse(ready.context().recipients().stream().anyMatch(person -> person.actorId().equals(world.player())));
    }

    /** A withheld phrase guards the task and is never sent; one the player typed is no secret in this task. */
    @Test
    void theGuardLeavesOutWhatThePlayerTyped() {
        execute(0, new TypedCommand.Wait(60));
        withhold(SECRET);
        withhold(PLOT);
        var plain = ready(world.campaign(), WORDS, null);
        assertEquals(Set.of(SECRET, PLOT), Set.copyOf(plain.context().guard().markers()));
        assertFalse(rendered(plain).contains(SECRET));
        var typed = ready(world.campaign(), "I say: " + SECRET.toUpperCase(java.util.Locale.ROOT), null);
        assertEquals(List.of(PLOT), typed.context().guard().markers());
        assertTrue(rendered(typed).contains("SEAL"), "the task is not refused for the player's own words");
    }

    /** Control characters become spaces, line ends one line feed, and no character is split. */
    @Test
    void wordsBecomeWhatTheContractCarries() {
        assertEquals("Go\nto the  grove\nnow 🌿", IntentContextAssembler.words("Go\r\nto\tthe\u0007 grove\rnow 🌿"));
        assertEquals("abc", IntentContextAssembler.cut("  abc  ", 3));
        assertEquals("ab", IntentContextAssembler.cut("ab🌿cd", 3));
        assertEquals("ab🌿", IntentContextAssembler.cut("ab🌿cd", 4));
    }

    private static Narrowed reading(IntentKind kind, Set<String> destinations) {
        return new Narrowed(kind, destinations, Set.of(), Set.of(), "Which one?", "This one");
    }

    private Assembly assemble(UUID campaign, String words, Narrowed narrowed) {
        return assembler.assemble(world.adventure(), campaign, reader.scene(world.owner(), world.adventure(), campaign,
                catalogs.pinned(world.owner(), world.adventure(), campaign)), words, narrowed);
    }

    private Assembly.Ready ready(UUID campaign, String words, Narrowed narrowed) {
        return assertInstanceOf(Assembly.Ready.class, assemble(campaign, words, narrowed));
    }

    /** The whole request a runtime would get. */
    private static String rendered(Assembly.Ready ready) {
        return new IntentContract().render(ready.context(), List.of()).instructions();
    }

    /** The short name of an ability. */
    private static String alias(Assembly.Ready ready, String ability) {
        return ready.aliases().abilities().entrySet().stream().filter(entry -> entry.getValue().equals(ability))
                .map(Map.Entry::getKey).findFirst().orElseThrow();
    }

    private static IntentContext.AbilityOption option(Assembly.Ready ready, String ability) {
        String alias = alias(ready, ability);
        return ready.context().abilities().stream().filter(option -> option.abilityId().equals(alias)).findFirst().orElseThrow();
    }

    private void execute(long revision, TypedCommand command) {
        executions.execute(world.owner(), world.adventure(), world.campaign(), new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision, command.type(), command.payload()));
    }

    /** Register a claim only its holders know, beside the first event. */
    private void withhold(String statement) {
        long sequence = jdbc.queryForObject("select max(sequence) from campaign_event where campaign_id = ?", Long.class,
                world.campaign());
        jdbc.update("insert into knowledge_claim (id, campaign_id, subject_ref, predicate, statement, statement_locale, disclosure, "
                + "truth, established_revision, established_world_time, established_event_sequence, truth_revision, "
                + "truth_event_sequence) values (?, ?, ?, 'STATEMENT', ?, 'en', 'HOLDERS', 'TRUE', 1, 60, ?, 1, ?)",
                UUID.randomUUID(), world.campaign(), "actor:" + world.warden(), statement, sequence, sequence);
    }

    /** Store a published narration of the only committed command, as the delivering job does. */
    private void publish(List<Map<String, Object>> passages) {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.update("update presentation_job set status = 'RUNNING', attempt_count = 1, fence = 1, "
                    + "lease_holder = gen_random_uuid(), lease_expires_at = clock_timestamp() + interval '1 hour', "
                    + "row_version = row_version + 1 where campaign_id = ?", world.campaign());
            assertEquals(1, jdbc.update("insert into narration_publication (campaign_id, operation_id, adventure_id, job_id, "
                    + "committed_revision, campaign_generation, passage_locale, locale_revision, glossary_revision, contract_version, "
                    + "template_hash, repaired, passages, suggestions, published_at) select campaign_id, operation_id, adventure_id, id, "
                    + "committed_revision, campaign_generation, 'en', 0, 0, 1, ?, false, ?::jsonb, '[]'::jsonb, now() from "
                    + "presentation_job where campaign_id = ?", "c".repeat(64), JSON.writeValueAsString(passages), world.campaign()));
        });
    }

    private static Map<String, Object> passage(UUID speaker, String text) {
        var passage = new LinkedHashMap<String, Object>();
        passage.put("kind", speaker == null ? "NARRATION" : "DIALOGUE");
        passage.put("speakerActorId", speaker == null ? null : speaker.toString());
        passage.put("speakerName", speaker == null ? null : "An older name");
        passage.put("text", text);
        passage.put("references", List.of());
        return passage;
    }

    /** Add the grove's name to the pack's terminology. */
    @SuppressWarnings("unchecked")
    private static void withTerm(Map<String, byte[]> files) {
        var resources = JSON.readValue(files.get("text-resources.json"), Map.class);
        var glossary = new java.util.ArrayList<Object>((List<Object>) resources.get("glossary"));
        glossary.add(Map.of("id", "grove", "field", "/name", "kind", "term"));
        resources.put("glossary", glossary);
        files.put("text-resources.json", JSON.writeValueAsBytes(resources));
    }
}
