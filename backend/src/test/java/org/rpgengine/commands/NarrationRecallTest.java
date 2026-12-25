package org.rpgengine.commands;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.rpgengine.corrections.CanonCorrections;
import org.rpgengine.inference.contract.NarrationContext;
import org.rpgengine.inference.contract.NarrationContract;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.Acquisition;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentDisclosure;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentStatus;
import org.rpgengine.knowledge.KnowledgeChange.Disclosure;
import org.rpgengine.knowledge.KnowledgeChange.Predicate;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.knowledge.KnowledgeChange.Truth;
import org.rpgengine.presentation.NarrationPort;
import org.rpgengine.presentation.PresentationEventStore;
import org.rpgengine.presentation.PresentationJobService;
import org.rpgengine.presentation.PresentationScopePort;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof of what the narrator is reminded of (P22.3, ADR 0074). Every turn is a real command whose narration is
 * published by the real job service; only the narrator's prose is scripted. The probes ask the same questions after 100, 300 and
 * 500 turns in each language, and say whether what matters is found and what the player must not learn stays out. The choice and
 * the wording are proven by {@code RecallTest}.
 */
@SpringBootTest
class NarrationRecallTest extends NarrationCampaign {
    private static final System.Logger LOG = System.getLogger(NarrationRecallTest.class.getName());
    /** Rendered size of the memories of one narration, as {@code Recall.MAX_BYTES} limits it. */
    private static final int MAX_BYTES = 1_600;
    /** Things people say on any road, English and Italian. None of them shares a telling word with a probe. */
    private static final String[][] SAID = {
            {"Shall we go on?", "Andiamo avanti?"}, {"Let us rest here for a while.", "Riposiamoci un poco."},
            {"Which way do we take?", "Che strada prendiamo?"}, {"Keep your eyes on the road.", "Tieni gli occhi sul sentiero."},
            {"It looks quiet today.", "Oggi sembra tutto tranquillo."},
            {"I would like something to eat.", "Vorrei mangiare qualcosa."},
            {"The wind is getting colder.", "Il vento diventa più freddo."},
            {"How far is the next stop?", "Quanto manca alla sosta?"}};
    private static final String[][] TOLD = {
            {"Warden nods and keeps walking.", "Warden annuisce e riprende a camminare."},
            {"The path bends between the trees.", "Il percorso piega tra gli alberi."},
            {"Rain begins to fall on the leaves.", "Comincia a piovere sulle foglie."},
            {"A bird sings from the hedge and falls silent.", "Un uccello canta dalla siepe e poi tace."},
            {"Nothing moves on the road.", "Lungo la strada non si muove nulla."},
            {"Your boots are heavy with mud.", "Gli stivali sono pesanti di fango."},
            {"The light fades behind the hills.", "La luce cala dietro le colline."},
            {"A hare crosses the meadow.", "Una lepre attraversa il prato."},
            {"The leaves rustle and the air smells of rain.", "Le foglie frusciano e l'aria sa di pioggia."}};
    /** The rest of the one conversation with the hermit: long enough that its lines must not count as separate meetings. */
    private static final String[][] HERMIT = {
            {"Do you live here alone?", "Vivi qui da solo?"}, {"Are the winters hard?", "Gli inverni sono duri?"},
            {"What do you eat?", "Che cosa mangi?"}, {"Do you sleep well?", "Dormi bene?"},
            {"Do you miss the town?", "Ti manca il paese?"}};
    @Autowired private CanonCorrections corrections;
    @Autowired private PresentationEventStore events;
    @Autowired private PresentationScopePort scopes;
    private final Map<UUID, NarrationPort.Passage> scripted = new ConcurrentHashMap<>();
    private SupportedLocale language = SupportedLocale.EN;
    private int turns;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    NarrationRecallTest() { }

    /**
     * After hundreds of turns the exact words of a pact, a person met once for a long talk with their broken promise, and a
     * corrected fact are found; a secret of somebody else, a pact between others and the corrected mistake, also where a later
     * scene repeats it, are not; a habitual phrase finds nothing.
     */
    @ParameterizedTest
    @EnumSource(SupportedLocale.class)
    void findsWhatMattersAfterHundredsOfTurns(SupportedLocale locale) {
        speak(locale);
        String pact = in("If the silver bell rings twice, meet me behind the old mill.",
                "Se la campana d'argento suona due volte, vediamoci dietro il vecchio mulino.");
        String debt = in("I owe you a jar of honey.", "Ti devo un vasetto di miele.");
        String broken = in("I will leave a lantern by the waystone for you.", "Lascerò per te una lanterna presso il cippo.");
        String wrong = in("The miller's name is Oswin.", "Il mugnaio si chiama Oswin.");
        String right = in("The miller's name is Edda.", "Il mugnaio si chiama Edda.");
        var secrets = List.of(in("key to the cellar", "chiave della cantina"), in("I will open the gate", "Aprirò il cancello"),
                "Oswin");

        turn(new TypedCommand.Speak(world.warden(), pact), null, in("Warden repeats the words under his breath.",
                "Warden ripete le parole sottovoce."));
        turn(new TypedCommand.Move("grove"), null, in("You reach the grove.", "Arrivi al boschetto."));
        turn(new TypedCommand.Speak(hermit, debt), hermit, in("Bring it before the first snow.", "Portalo prima della neve."));
        for (String[] line : HERMIT) {
            turn(new TypedCommand.Speak(hermit, in(line[0], line[1])), null, in("A shrug is the answer.",
                    "Un'alzata di spalle è la risposta."));
        }
        breach(hermit, broken);
        turn(new TypedCommand.Move("trailhead"), null, in("You walk back to the shelter.", "Torni al riparo."));
        claim(world.warden(), Stance.KNOWS, Acquisition.OBSERVED, Disclosure.HOLDERS, Truth.TRUE,
                in("The key to the cellar lies under the third stone.", "La chiave della cantina è sotto la terza pietra."));
        internal(new KnowledgeChange.Commitment(UUID.randomUUID(), CommitmentKind.PROMISE, world.warden(), world.lurker(), null,
                in("I will open the gate at midnight.", "Aprirò il cancello a mezzanotte."), locale.tag(), true,
                CommitmentDisclosure.PARTIES, null, 0));
        UUID mistaken = taught(turn(new TypedCommand.Speak(world.warden(), in("Who grinds the flour?", "Chi macina la farina?")),
                world.warden(), wrong), wrong);
        turn(new TypedCommand.Speak(world.warden(), in("Is the miller at home?", "Il mugnaio è in casa?")), null,
                in("Oswin waves from a window.", "Oswin saluta da una finestra."));
        correct(mistaken, right);

        for (int checkpoint : new int[] {100, 300, 500}) {
            while (turns < checkpoint) {
                String[] told = TOLD[turns % TOLD.length];
                turn(turns % 10 == 0 ? new TypedCommand.Wait(14_400) : new TypedCommand.Speak(world.warden(),
                        in(SAID[turns % SAID.length][0], SAID[turns % SAID.length][1])), null, in(told[0], told[1]));
            }
            String at = locale.tag() + " " + checkpoint + ": ";
            var words = recalled(ask(in("Do you remember the silver bell?", "Ti ricordi della campana d'argento?"), secrets));
            assertTrue(!words.isEmpty() && words.getFirst().equals(in("recall.1|Memory of day 1. Player to Warden: \"" + pact
                    + "\". As told then: \"Warden repeats the words under his breath.\".",
                    "recall.1|Ricordo del giorno 1. Player a Warden: \"" + pact
                    + "\". Racconto di allora: \"Warden ripete le parole sottovoce.\".")), at + words);
            var person = recalled(ask(in("What became of the Hermit?", "Che fine ha fatto Hermit?"), secrets));
            assertTold(at, person, debt, in("promise of Hermit to Player: \"" + broken + "\". Outcome, day 1: broken.",
                    "promessa di Hermit a Player: \"" + broken + "\". Esito, giorno 1: parola non mantenuta."),
                    in("Last place where Player saw Hermit: Lantern Grove, day 1.",
                            "Ultimo luogo in cui Player ha visto Hermit: Boschetto delle lanterne, giorno 1."));
            assertTold(at, recalled(ask(in("What is the miller called?", "Come si chiama il mugnaio?"), secrets)),
                    in("Player knows: \"" + right + "\".", "Player sa: \"" + right + "\"."));
            ask(in("What lies under the third stone, and who opens the gate at midnight?",
                    "Che cosa c'è sotto la terza pietra, e chi apre il cancello a mezzanotte?"), secrets);
            assertEquals(List.of(), recalled(ask(in(SAID[0][0], SAID[0][1]), secrets)), at + "a habitual phrase");
        }
    }

    /** The latest ten commits are still in the narrator's conversation, so they are not recalled; the one before them is. */
    @Test
    void theLatestScenesAreNotRecalled() {
        turn(new TypedCommand.Speak(world.warden(), "Meet me behind the old mill."), null, "Warden nods.");
        assertEquals(List.of(), recalled(ask("Where is the old mill?", List.of())));
        while (revision() < 9) {
            turn(new TypedCommand.Wait(60), null, "Nothing moves.");
        }
        assertEquals(List.of(), recalled(ask("Where is the old mill?", List.of())));
        assertEquals(List.of("recall.1|Memory of day 1. Player to Warden: \"Meet me behind the old mill.\". As told then: "
                + "\"Warden nods.\"."), recalled(ask("Where is the old mill?", List.of())));
    }

    /** Whoever broke a promise to the player is met with it, whatever is said; an open one is told by the scene card alone. */
    @Test
    void aBrokenPromiseNeedsNoWord() {
        breach(world.warden(), "I will bring your coat back.");
        promise(world.warden(), world.player(), "I will show you the ford before dusk.");
        var context = narrated(execute(new TypedCommand.Speak(world.warden(), "Good morning")));
        assertEquals(List.of("recall.1|Memory of day 1: promise of Warden to Player: \"I will bring your coat back.\". "
                + "Outcome, day 1: broken."), recalled(context));
        assertTrue(facts(context).contains("scene.promise.1|Open promise of Warden to Player: \"I will show you the ford before "
                + "dusk.\"."));
    }

    /** What the player holds is told as they hold it, common knowledge as such, and what only somebody else holds never. */
    @Test
    void tellsOnlyWhatThePlayerHolds() {
        claim(world.player(), Stance.RUMORED, Acquisition.TOLD, Disclosure.HOLDERS, Truth.FALSE, "The lighthouse is haunted.");
        claim(world.warden(), Stance.KNOWS, Acquisition.OBSERVED, Disclosure.HOLDERS, Truth.TRUE,
                "The lighthouse hides a smuggler.");
        claim(null, null, null, Disclosure.COMMON, Truth.TRUE, "The lighthouse burns every night.");
        claim(null, null, null, Disclosure.HOLDERS, Truth.TRUE, "The lighthouse will fall.");
        assertEquals(List.of("recall.1|Rumor that reached Player: \"The lighthouse is haunted.\".",
                "recall.2|Common knowledge: \"The lighthouse burns every night.\"."),
                recalled(narrated(execute(new TypedCommand.Speak(world.warden(), "What do people say about the lighthouse?")))));
    }

    /** Somebody named is found where the player was told they are, and that it was only told is said. */
    @Test
    void namesTheReportedPlaceOfSomebodyAbsent() {
        internal(new KnowledgeChange.Sighting(world.player(), hermit, "grove", world.warden(), 0));
        assertEquals(List.of("recall.1|Last place where Player was told Hermit was: Lantern Grove, day 1."),
                recalled(narrated(execute(new TypedCommand.Speak(world.warden(), "Where is the Hermit?")))));
    }

    /** An ability used on a person is a scene with them, although the event names them only in its list of targets. */
    @Test
    void whatIsDoneToAPersonIsAMeeting() {
        turn(new TypedCommand.Move("grove"), null, "You reach the grove.");
        turn(new TypedCommand.UseAbility("focus", List.of(hermit)), null, "The cloth is clean now.");
        turn(new TypedCommand.Move("trailhead"), null, "You walk back to the shelter.");
        while (revision() < 13) {
            turn(new TypedCommand.Wait(60), null, "Nothing moves.");
        }
        assertTold("", recalled(ask("What became of the Hermit?", List.of())), "\"The cloth is clean now.\"");
    }

    /** A verb of one language is a function word of the other, so an Italian "come" finds no English text with that verb. */
    @Test
    void functionWordsOfEitherLanguageAreNoClues() {
        claim(null, null, null, Disclosure.COMMON, Truth.TRUE, "Strangers come from the north.");
        speak(SupportedLocale.IT);
        assertEquals(List.of(), recalled(narrated(execute(new TypedCommand.Speak(world.warden(), "Come si chiama il mugnaio?")))));
    }

    /** A search that cannot finish costs the memories, not the narration, and the next attempt has them again. */
    @Test
    void aSearchThatCannotFinishLeavesTheMemoriesOut() throws SQLException {
        breach(world.warden(), "I will bring your coat back.");
        var operation = execute(new TypedCommand.Speak(world.warden(), "Good morning"));
        try (var other = Objects.requireNonNull(jdbc.getDataSource()).getConnection(); var statement = other.createStatement()) {
            other.setAutoCommit(false);
            statement.execute("lock table narration_publication in access exclusive mode");
            var context = narrated(operation);
            assertEquals(List.of(), recalled(context));
            assertTrue(facts(context).stream().anyMatch(fact -> fact.startsWith("scene.place|")), facts(context).toString());
            other.rollback();
        }
        assertEquals(1, recalled(narrated(operation)).size());
    }

    /** Play the campaign in this language from now on. */
    private void speak(SupportedLocale locale) {
        language = locale;
        if (locale != SupportedLocale.EN) {
            jdbc.update("update presentation_campaign_settings set narrative_locale = ?, locale_revision = locale_revision + 1, "
                    + "updated_at = now(), row_version = row_version + 1 where campaign_id = ?", locale.tag(), world.campaign());
        }
    }

    /** The text for the campaign's language. */
    private String in(String english, String italian) {
        return language == SupportedLocale.IT ? italian : english;
    }

    /** Ask the warden something, check what no narration may contain and the size, and publish an answer that says nothing. */
    private NarrationContext ask(String words, List<String> secrets) {
        long start = System.nanoTime();
        var operation = execute(new TypedCommand.Speak(world.warden(), words));
        long committed = System.nanoTime();
        var context = narrated(operation);
        LOG.log(System.Logger.Level.INFO, "Recall probe {0} after {1} turns: commit {2} us, context {3} us", language.tag(), turns,
                (committed - start) / 1_000, (System.nanoTime() - committed) / 1_000);
        for (String secret : secrets) {
            assertFalse(context.toString().contains(secret), secret);
        }
        assertTrue(String.join("", recalled(context)).getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES);
        publish(operation, null, in("Warden thinks about it.", "Warden ci pensa."));
        return context;
    }

    /** One whole turn: the command commits and its narration is published. */
    private OperationAdmissionService.OperationView turn(TypedCommand command, UUID speaker, String told) {
        var operation = execute(command);
        publish(operation, speaker, told);
        return operation;
    }

    /** Publish scripted prose through the real job service, as words of the speaker when there is one. */
    private void publish(OperationAdmissionService.OperationView operation, UUID speaker, String told) {
        String name = speaker == null ? null
                : jdbc.queryForObject("select display_name from actor where id = ?", String.class, speaker);
        scripted.put(operation.operationId(), new NarrationPort.Passage(speaker == null ? NarrationPort.PassageKind.NARRATION
                : NarrationPort.PassageKind.CHARACTER_SPEECH, speaker, name, told, List.of("event.1")));
        new PresentationJobService(entities, jdbc, manager, this::narrate, events, scopes).drain(16);
        assertEquals(1, jdbc.queryForObject("select count(*) from narration_publication where operation_id = ?", Integer.class,
                operation.operationId()));
        turns++;
    }

    /** The scripted narrator: it has prose for the played turns and nothing to say about internal commits. */
    private NarrationPort.Result narrate(NarrationPort.Request request) {
        var passage = scripted.get(request.operationId());
        if (passage == null) {
            return NarrationPort.Result.of(NarrationPort.Outcome.UNAVAILABLE);
        }
        var bound = jdbc.queryForMap("select locale_revision, glossary_revision from presentation_campaign_settings where "
                + "campaign_id = ?", request.campaignId());
        return NarrationPort.Result.delivered(new NarrationPort.Publication(language,
                ((Number) bound.get("locale_revision")).longValue(), ((Number) bound.get("glossary_revision")).longValue(),
                new NarrationContract().templateHash(), false, List.of(passage), List.of(), null, null, null));
    }

    /** Record a promise to the player and that it was broken. */
    private void breach(UUID debtor, String terms) {
        UUID promise = UUID.randomUUID();
        internal(new KnowledgeChange.Commitment(promise, CommitmentKind.PROMISE, debtor, world.player(), null, terms,
                language.tag(), true, CommitmentDisclosure.PARTIES, null, 0));
        internal(new KnowledgeChange.Resolution(promise, 0, CommitmentStatus.BROKEN, 0));
    }

    /** Record a statement about the grove and, when there is a holder, how they hold it. */
    private void claim(UUID holder, Stance stance, Acquisition acquisition, Disclosure disclosure, Truth truth,
            String statement) {
        UUID claim = UUID.randomUUID();
        internal(new KnowledgeChange.Claim(claim, "location:grove", Predicate.STATEMENT, null, null, null, statement,
                language.tag(), disclosure, truth, null, 0));
        if (holder != null) {
            internal(new KnowledgeChange.Belief(UUID.randomUUID(), holder, claim, stance, acquisition,
                    acquisition == Acquisition.TOLD ? world.warden() : null, null, null, 0));
        }
    }

    /** Let the player know a statement from the very words of a scene; no command can teach one yet (P22.5). */
    private UUID taught(OperationAdmissionService.OperationView lesson, String statement) {
        UUID claim = UUID.randomUUID();
        jdbc.update("insert into knowledge_claim (id, campaign_id, subject_ref, predicate, statement, statement_locale, "
                + "disclosure, truth, established_revision, established_world_time, established_event_sequence, truth_revision, "
                + "truth_event_sequence) select ?, e.campaign_id, 'location:grove', 'STATEMENT', ?, ?, 'HOLDERS', 'TRUE', "
                + "e.state_revision, e.world_time_seconds, e.sequence, e.state_revision, e.sequence from campaign_event e where "
                + "e.operation_id = ? and e.event_type = 'SPEECH_DELIVERED'", claim, statement, language.tag(),
                lesson.operationId());
        jdbc.update("insert into knowledge_belief (id, campaign_id, holder_actor_id, claim_id, stance, acquisition, "
                + "informant_actor_id, learned_revision, learned_world_time, learned_event_sequence) select ?, e.campaign_id, ?, "
                + "?, 'KNOWS', 'TOLD', ?, e.state_revision, e.world_time_seconds, e.sequence from campaign_event e where "
                + "e.operation_id = ? and e.event_type = 'SPEECH_DELIVERED'", UUID.randomUUID(), world.player(), claim,
                world.warden(), lesson.operationId());
        return claim;
    }

    /** Correct a statement as the owner does: preview, then apply what was previewed. */
    private void correct(UUID claim, String statement) {
        var request = new CanonCorrections.Request(UUID.randomUUID().toString(), revision(), claim, Truth.TRUE, statement,
                language.tag(), null, "The name was wrong.");
        corrections.apply(world.owner(), world.adventure(), world.campaign(), request,
                corrections.preview(world.owner(), world.adventure(), world.campaign(), request).sha256());
    }

    /** The memories among the background facts. */
    private static List<String> recalled(NarrationContext context) {
        return facts(context).stream().filter(fact -> fact.startsWith("recall.")).toList();
    }

    private static void assertTold(String at, List<String> recalled, String... texts) {
        for (String text : texts) {
            assertTrue(recalled.stream().anyMatch(fact -> fact.contains(text)), at + text + " not in " + recalled);
        }
    }
}
