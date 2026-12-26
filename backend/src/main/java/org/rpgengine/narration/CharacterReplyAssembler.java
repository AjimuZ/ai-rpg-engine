package org.rpgengine.narration;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.rpgengine.inference.contract.CharacterReplyContext;
import org.rpgengine.inference.contract.CharacterReplyContext.Persona;
import org.rpgengine.inference.contract.CharacterReplyContext.Speaker;
import org.rpgengine.inference.contract.CharacterReplyContext.Voice;
import org.rpgengine.inference.contract.CharacterStance;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.narration.SceneCard.Person;
import org.rpgengine.presentation.NarrationPort;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.Relationships;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Builds the context in which one person answers the words said to them (P22.6-C, ADR 0082), in one read-only repeatable-read
 * snapshot. The answer takes the place of the narration of the same operation, so an operation is either a line to one person, and then
 * that person answers it, or the narrator tells it.
 *
 * <p><b>When a person answers.</b> All of these hold, and otherwise the narrator tells the operation as always:
 * <ul>
 *   <li>its public events are the words of the player's character to one person and what those words did between the two: a name, a
 *       fact or a rumor the person tells, a promise made or ended. A quest that becomes available or moves on with those words is only
 *       in the journal, and the person hears nothing of it (P22.8). Anything else that happened needs the narrator;</li>
 *   <li>it is the campaign's latest commit, so the scene and the bond are those of that moment;</li>
 *   <li>the player's character perceives the person, who is alive and there;</li>
 *   <li>the pinned pack can be read, its root pack defines the person, and what they are inside does not repeat a statement or a fact
 *       of the adventure that the player's character has not learned.</li>
 * </ul>
 *
 * <p><b>What the person is given.</b> Their own card with the persona and the boundaries, which no other task reads; what happened just
 * now; the place, the time and who else is there; an authored moment that waits for the player's decision, without what its author tells
 * the narrator (P22.11-B); what the two are to each other and what is open between them; and what {@link PersonalMemoryReader} lets them
 * remember and know. Of what only they know nothing is supplied. The stances they may take are computed here ({@link #stances}).
 *
 * <p>The names inside the persona and the boundaries are the author's: a person the player knows only by a label is called by it here
 * too.
 */
@Component
public class CharacterReplyAssembler {
    /** Version label of this audience policy; its hash is part of the session scope, so a change of the rules renews the sessions. */
    static final String POLICY = "rpgengine.narration.character-policy.v4";
    private static final String POLICY_HASH = NarrationContextAssembler.sha256(POLICY);
    /** What words to one person can do between the two. */
    private static final Set<String> BETWEEN = Set.of("NAME_LEARNED", "FACT_LEARNED", "RUMOR_HEARD", "PROMISE_MADE", "PROMISE_KEPT",
            "PROMISE_BROKEN", "PROMISE_RELEASED", "BOND_DEEPENED");
    /** What words can move in the player's journal, which is nothing the person could know of (P22.8). */
    private static final Set<String> JOURNAL = Set.of("QUEST_AVAILABLE", "QUEST_OBJECTIVE_SATISFIED");
    /** Longest one statement of the snapshot may take: without the answer's context the narrator tells the operation. */
    private static final int STATEMENT_MILLIS = 1_500;
    private static final System.Logger LOG = System.getLogger(CharacterReplyAssembler.class.getName());

    private final JdbcTemplate jdbc;
    private final SceneTexts texts;
    private final SceneReader scenes;
    private final PersonalMemoryReader memories;
    private final TransactionTemplate reader;

    /**
     * @param jdbc JDBC access joined to the read snapshot
     * @param texts texts of pinned revisions
     * @param manager shared transaction manager
     */
    CharacterReplyAssembler(JdbcTemplate jdbc, SceneTexts texts, PlatformTransactionManager manager) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.texts = Objects.requireNonNull(texts, "texts");
        scenes = new SceneReader(jdbc);
        memories = new PersonalMemoryReader(jdbc);
        reader = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        reader.setReadOnly(true);
        reader.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reader.setTimeout(10);
    }

    /**
     * Assemble the context of an answer.
     *
     * @param request committed operation references
     * @return the context, or empty when the narrator tells the operation, also because the context cannot be read now
     * @throws IllegalStateException inside an ambient transaction
     */
    public Optional<CharacterReplyContext> assemble(NarrationPort.Request request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("a character's context requires an independent snapshot");
        }
        try {
            // Texts load before the snapshot, because compiling a pack must not hold it open; the snapshot checks the revision.
            var revisions = jdbc.query("select content_revision_id from campaign where id = ? and adventure_id = ?",
                    (row, index) -> row.getObject(1, UUID.class), request.campaignId(), request.adventureId());
            if (revisions.isEmpty()) {
                return Optional.empty();
            }
            UUID revision = revisions.getFirst();
            var content = texts.load(request.adventureId(), revision);
            var hidden = texts.hidden(request.adventureId(), revision);
            return content.isEmpty() || hidden.isEmpty() ? Optional.empty() : Objects.requireNonNull(reader.execute(status -> {
                jdbc.execute("set local statement_timeout = " + STATEMENT_MILLIS);
                return read(request, revision, content.get(), hidden.get());
            }));
        } catch (DataAccessException | TransactionException | IllegalArgumentException failed) {
            // An argument is refused when a stored text does not fit the context; the narrator can still tell the line.
            LOG.log(System.Logger.Level.WARNING, "A person's answer cannot be prepared, the narrator tells the scene: {0}",
                    failed.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /**
     * Whether a person can still be heard. A narration can be asked for again much later, and somebody who has died or gone away since
     * their context was read says nothing any more.
     *
     * @param campaign campaign scope
     * @param person who answered
     * @return true while they are alive and in a place
     */
    boolean heard(UUID campaign, UUID person) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists (select 1 from actor where campaign_id = ? and id = ? and "
                + "life_status in ('ACTIVE', 'CAPTIVE'))", Boolean.class, campaign, person));
    }

    /** Read every part inside the snapshot; see the class description for what may be read. */
    private Optional<CharacterReplyContext> read(NarrationPort.Request request, UUID loaded, SceneTexts.Content content,
            SceneTexts.Hidden hidden) {
        UUID campaign = request.campaignId();
        CommittedOperation operation = CommittedOperation.read(jdbc, request).operation();
        if (operation == null || operation.stateRevision() != request.committedRevision() || !operation.revision().equals(loaded)) {
            return Optional.empty();
        }
        UUID player = operation.player();
        var events = operation.events().stream().filter(event -> !JOURNAL.contains(event.type())).toList();
        UUID who = addressed(events, player);
        if (who == null || events.size() > CharacterReplyContext.MAX_HEARD) {
            return Optional.empty();
        }
        SupportedLocale locale = operation.locale();
        Map<UUID, String> names = KnownNames.of(jdbc, campaign, player, operation.people());
        List<PublicFact> heard = names.containsKey(player) ? operation.statements(events, names) : null;
        if (heard == null) {
            return Optional.empty();
        }
        var moment = new SceneReader.Moment(campaign, player, names.get(player), operation.stateRevision(), operation.worldSeconds(),
                locale);
        var scene = scenes.read(moment, content, List.of(who));
        var self = scene.people().stream().filter(person -> person.actorId().equals(who)).findFirst().orElse(null);
        var places = jdbc.query("select definition_id, location_id from actor where campaign_id = ? and id = ? and life_status in "
                + "('ACTIVE', 'CAPTIVE')", (row, index) -> new String[] {row.getString(1), row.getString(2)}, campaign, who);
        var mind = self == null || places.isEmpty() || places.getFirst()[0] == null ? null
                : hidden.minds().get(places.getFirst()[0]);
        if (mind == null) {
            return Optional.empty();
        }
        var others = scene.people().stream().filter(person -> !person.actorId().equals(who)).toList();
        var facts = new ArrayList<>(SceneCard.facts(new SceneCard.Scene(locale, scene.player(), scene.worldSeconds(), scene.place(),
                scene.placeDescription(), others.stream().map(person -> new Person(person.actorId(), person.name(), person.role(),
                        null, null, person.captive())).toList(),
                scenes.promises(moment, List.of(self)), scene.bonds().stream().filter(bond -> bond.actorId().equals(who)).toList(),
                List.of(), List.of(), scene.calendar(), scene.authored() == null ? null : scene.authored().withoutBrief())));
        facts.addAll(memories.read(moment, operation.said(), self, places.getFirst()[1],
                others.stream().map(Person::actorId).collect(Collectors.toSet()), content));
        var labels = labels(campaign, player);
        var boundaries = labels.in(mind.boundaries());
        var speaker = new Speaker(who, SceneCard.shorten(self.name(), SceneCard.MAX_LABEL), self.captive(),
                self.role() == null ? null : SceneCard.shorten(self.role().value(), SceneCard.MAX_LABEL),
                self.description() == null ? null : SceneCard.excerpt(self.description().value()), voice(self.voice(), locale),
                mind.persona() == null ? null : new Persona(labels.in(mind.persona().traits()), labels.in(mind.persona().values()),
                        labels.in(mind.persona().fears()), labels.in(mind.persona().never())), boundaries);
        var stances = stances(Relationships.leaning(jdbc, campaign, mind.bond(), who, player), memories.lastDeed(moment, who),
                !boundaries.isEmpty());
        // The card is compared as the author wrote it and as it is given, because a name in it may have become a label.
        var withheld = new Withheld(memories.unlearned(moment, who, hidden.facts()), labels::in);
        if (withheld.in(inside(mind.persona(), mind.boundaries())) || withheld.in(inside(speaker.persona(), boundaries))) {
            return Optional.empty();
        }
        return Optional.of(new CharacterReplyContext(operation.binding(request, taskId(request), POLICY_HASH), speaker,
                SceneCard.shorten(names.get(player), SceneCard.MAX_LABEL), stances, heard, facts, List.of(),
                withheld.guard(shown(speaker, heard, facts))));
    }

    /** The texts of a context that the player has read or may read. */
    private static List<String> shown(Speaker speaker, List<PublicFact> heard, List<PublicFact> facts) {
        var shown = new ArrayList<String>();
        heard.forEach(fact -> shown.add(fact.text()));
        facts.forEach(fact -> shown.add(fact.text()));
        shown.add(speaker.name());
        shown.addAll(Stream.of(speaker.role(), speaker.description()).filter(Objects::nonNull).toList());
        if (speaker.voice() != null) {
            shown.add(speaker.voice().manner());
            shown.addAll(speaker.voice().avoid());
            shown.addAll(speaker.voice().lines());
        }
        return shown;
    }

    /** The texts of a card that the player never reads. */
    private static List<String> inside(Persona persona, List<String> boundaries) {
        var inside = new ArrayList<>(boundaries);
        if (persona != null) {
            Stream.of(persona.traits(), persona.values(), persona.fears(), persona.never()).forEach(inside::addAll);
        }
        return inside;
    }

    /**
     * Find whom an operation is a line to.
     *
     * @param events the operation's public events, those of the journal left out
     * @param player the player's character
     * @return the one person spoken to, or null when nobody was or when something else happened too
     */
    static UUID addressed(List<CommittedOperation.Event> events, UUID player) {
        UUID person = null;
        for (var event : events) {
            if (event.type().equals("SPEECH_DELIVERED")) {
                if (person != null || !player.toString().equals(event.payload().path("speakerActorId").asString(""))) {
                    return null;
                }
                person = UUID.fromString(event.payload().path("recipientActorId").asString());
            }
        }
        if (person == null || person.equals(player)) {
            return null;
        }
        for (var event : events) {
            // Somebody else's promise that ends now, or a name somebody else gives, is not between the two.
            if (!event.type().equals("SPEECH_DELIVERED")
                    && !(BETWEEN.contains(event.type()) && between(event, player.toString(), person.toString()))) {
                return null;
            }
        }
        return person;
    }

    /** Whether the person tells the player something in an event, or the two are the parties of its promise or its bond. */
    private static boolean between(CommittedOperation.Event event, String player, String person) {
        var payload = event.payload();
        if (event.type().startsWith("PROMISE_")) {
            return Set.of(player, person).equals(new HashSet<>(List.of(payload.path("debtorActorId").asString(""),
                    payload.path("creditorActorId").asString(""))));
        }
        if (event.type().equals("BOND_DEEPENED")) {
            return person.equals(payload.path("counterpartyActorId").asString(""));
        }
        // Somebody who gives their own name is not called an informant.
        String teller = payload.path("informantActorId").asString("");
        return person.equals(teller.isEmpty() ? payload.path("personActorId").asString("") : teller);
    }

    /**
     * Compute how a person can meet the words. The bond and what the player's character last did add up: somebody who thinks well of the
     * character and was just let down is on their guard, and somebody who does not and was just helped is no longer cold.
     *
     * @param leaning which way the bond leans, 1, 0 or -1
     * @param deed what the player's character last did to the person, 1, 0 or -1
     * @param refuses whether the person refuses something, which then can always be a reason to hold to it
     * @return the two stances that fit, and refusing when there is something to refuse
     */
    static List<CharacterStance> stances(int leaning, int deed, boolean refuses) {
        var stances = new ArrayList<>(switch (Integer.signum(leaning + deed)) {
            case 1 -> List.of(CharacterStance.WARM, CharacterStance.PLAIN);
            case -1 -> List.of(CharacterStance.COLD, CharacterStance.GUARDED);
            default -> List.of(CharacterStance.PLAIN, CharacterStance.GUARDED);
        });
        if (refuses) {
            stances.add(CharacterStance.REFUSING);
        }
        return List.copyOf(stances);
    }

    /** The voice in the language of the answer: words to avoid and sample lines of another language say nothing about it. */
    private static Voice voice(SceneCard.Voice voice, SupportedLocale locale) {
        return voice == null ? null : new Voice(SceneCard.shorten(voice.manner().value(), SceneCard.MAX_MANNER),
                voice.avoid() == null || voice.avoid().locale() != locale ? List.of() : Arrays.stream(voice.avoid().value().split(","))
                        .map(String::strip).filter(phrase -> !phrase.isEmpty()).toList(),
                locale == SupportedLocale.IT ? voice.address() : null,
                voice.lines().stream().filter(line -> line.locale() == locale && line.value().length() <= SceneCard.MAX_LINE)
                        .limit(SceneCard.MAX_LINES).map(SceneCard.Text::value).toList());
    }

    /** What the player calls everybody whose name they do not know, by that name; of two people with one name, the first. */
    private Withheld.Labels labels(UUID campaign, UUID player) {
        var labels = new HashMap<String, String>();
        jdbc.query("select a.display_name, a.known_as from actor a where a.campaign_id = ? and a.kind = 'NPC' and not "
                + "actor_name_known(?, a) order by a.id", row -> {
                    labels.putIfAbsent(row.getString(1), row.getString(2));
                }, campaign, player);
        return Withheld.Labels.of(labels);
    }

    /** Contract task identity of one job attempt, distinct from the narrator's of the same attempt. */
    private static UUID taskId(NarrationPort.Request request) {
        return UUID.nameUUIDFromBytes(("character-reply:" + request.jobId() + ":" + request.attempt()).getBytes(StandardCharsets.UTF_8));
    }
}
