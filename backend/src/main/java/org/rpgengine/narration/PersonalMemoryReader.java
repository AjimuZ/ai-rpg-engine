package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.narration.PersonalMemory.Candidate;
import org.rpgengine.narration.PersonalMemory.Memory;
import org.rpgengine.narration.SceneCard.Person;
import org.rpgengine.narration.SceneReader.Moment;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.Episodes;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads, inside the caller's snapshot, what one person remembers and knows that they may say to the player's character (P22.6-C, ADR
 * 0082):
 * <ul>
 *   <li>their own memories ({@code actor_episode}): without a row they do not remember. A memory of a statement the owner has since
 *       corrected is left out, and so is one of a romance while the player has turned romance off;</li>
 *   <li>what they said then, from the narration that was shown;</li>
 *   <li>statements they hold, or everybody knows, that the player's character has too. What only the person knows is not read: it
 *       reaches the player through an event that teaches it, never through free words.</li>
 * </ul>
 * People are called what the player calls them. Nothing is written.
 */
final class PersonalMemoryReader {
    /** Memories and statements examined: the first pinned memory, then the pinned ones, then the newest. */
    private static final int MAX_ROWS = 500;
    /** Most statements told. */
    static final int MAX_BELIEFS = 4;
    /** How long what the player's character did still decides how a person meets it. */
    static final long FRESH_SECONDS = 7 * 24 * 3_600L;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;
    private final RecallReader recall;
    private final LatelySaid lately;

    /** @param jdbc JDBC access joined to the caller's snapshot */
    PersonalMemoryReader(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        recall = new RecallReader(jdbc);
        lately = new LatelySaid(jdbc);
    }

    /** One stored memory. */
    private record Row(UUID operation, long revision, long seconds, boolean pinned, String location, boolean with) {
    }

    /**
     * Read and word what a person brings to an answer.
     *
     * @param moment the commit being answered, the campaign's current one
     * @param words what the player's character said in it
     * @param person who answers
     * @param here where they are
     * @param present everybody else who is here
     * @param content texts of the pinned revision
     * @return the latest exchanges, the memories and the statements, in this order
     */
    List<PublicFact> read(Moment moment, String words, Person person, String here, Set<UUID> present, SceneTexts.Content content) {
        UUID who = person.actorId();
        var cue = recall.cue(moment, words);
        var recent = lately.with(moment.campaign(), moment.player(), who, moment.revision()).stream()
                .filter(exchange -> !cue.withdrawn().contains(exchange.operation())).toList();
        var rows = rows(moment, who, present);
        var candidates = new LinkedHashMap<UUID, Candidate>();
        boolean more = rows.size() == MAX_ROWS || older(moment, who);
        for (Row row : rows) {
            if (cue.withdrawn().contains(row.operation())) {
                more = true;
            } else if (recent.stream().noneMatch(exchange -> exchange.operation().equals(row.operation()))) {
                var found = cue.scenes().get(row.operation());
                candidates.merge(row.operation(), new Candidate(row.operation(), row.revision(), row.pinned(),
                        row.location() != null && row.location().equals(here), row.with(),
                        (moment.worldSeconds() - row.seconds()) / (24 * 3_600L), found == null ? 0 : cue.worth().of(found.clues())),
                        (one, other) -> new Candidate(one.operation(), one.revision(), one.pinned() || other.pinned(),
                                one.here() || other.here(), one.with() || other.with(), one.days(),
                                Math.max(one.worth(), other.worth())));
            }
        }
        var chosen = PersonalMemory.choose(candidates.values());
        var memories = memories(moment, who, chosen, content);
        more |= memories.size() < candidates.size();
        var facts = new ArrayList<>(LatelySaid.facts(recent, moment.playerName(), moment.locale()));
        facts.addAll(PersonalMemory.facts(memories, person.name(), moment.playerName(), more, !recent.isEmpty(), moment.locale()));
        facts.addAll(beliefs(moment, who, person.name(), cue));
        return List.copyOf(facts);
    }

    /** The memories of a person before the commit being answered: in a long life only later unpinned ones are not examined. */
    private List<Row> rows(Moment moment, UUID person, Set<UUID> present) {
        String[] others = present.stream().map(UUID::toString).toArray(String[]::new);
        return jdbc.query("select e.operation_id, p.episode_revision, p.episode_world_time, p.pinned, p.location_id, exists (select 1 "
                + "from jsonb_each_text(e.payload) v where v.value = any(cast(? as text[]))) from actor_episode p join campaign_event e "
                + "on e.campaign_id = p.campaign_id and e.sequence = p.event_sequence where p.campaign_id = ? and p.actor_id = ? and "
                + "p.episode_revision < ? order by (p.event_sequence = (select min(f.event_sequence) from actor_episode f where "
                + "f.campaign_id = p.campaign_id and f.actor_id = p.actor_id and f.pinned)) desc, p.pinned desc, p.event_sequence "
                + "desc limit ?",
                (row, index) -> new Row(row.getObject(1, UUID.class), row.getLong(2), row.getLong(3), row.getBoolean(4),
                        row.getString(5), row.getBoolean(6)), others, moment.campaign(), person, moment.revision(), MAX_ROWS);
    }

    /** Whether the player's character spoke to the person before people's memories were recorded. */
    private boolean older(Moment moment, UUID person) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists (select 1 from campaign_event e where e.campaign_id = ? and "
                + "e.state_revision < ? and e.visibility = 'PUBLIC' and e.event_type = 'SPEECH_DELIVERED' and e.payload ->> "
                + "'recipientActorId' = ? and not exists (select 1 from actor_episode p where p.campaign_id = e.campaign_id and "
                + "p.actor_id = ? and p.episode_revision = e.state_revision))", Boolean.class, moment.campaign(), moment.revision(),
                person.toString(), person));
    }

    /** What is remembered of one operation while its events are read. */
    private static final class Draft {
        private final List<JsonNode> payloads = new ArrayList<>();
        private final List<String> types = new ArrayList<>();
        private final List<Integer> versions = new ArrayList<>();
        private Episodes.Role role;
        private boolean noticed;
        private String location;
        private long seconds;
        private String said;
        private SupportedLocale saidIn;
    }

    /** Load the chosen memories: the events the person remembers, the words said to them, and what they said. */
    private List<Memory> memories(Moment moment, UUID person, List<Candidate> chosen, SceneTexts.Content content) {
        if (chosen.isEmpty()) {
            return List.of();
        }
        String[] operations = chosen.stream().map(candidate -> candidate.operation().toString()).toArray(String[]::new);
        var drafts = new HashMap<UUID, Draft>();
        var people = new HashSet<UUID>();
        jdbc.query("select e.operation_id, e.event_type, e.event_version, e.payload::text, p.role, p.noticed, p.location_id, "
                + "e.world_time_seconds from campaign_event e left join actor_episode p on p.campaign_id = e.campaign_id and "
                + "p.event_sequence = e.sequence and p.actor_id = ? where e.campaign_id = ? and e.operation_id = any(cast(? as uuid[])) "
                + "and e.visibility = 'PUBLIC' and (p.actor_id is not null or e.event_type = 'SPEECH_DELIVERED' and e.payload ->> "
                + "'recipientActorId' = ?) order by e.sequence",
                row -> {
                    var draft = drafts.computeIfAbsent(row.getObject(1, UUID.class), operation -> new Draft());
                    var payload = JSON.readTree(row.getString(4));
                    draft.types.add(row.getString(2));
                    draft.versions.add(row.getInt(3));
                    draft.payloads.add(payload);
                    draft.seconds = row.getLong(8);
                    people.addAll(EventStatements.referencedActors(payload));
                    String role = row.getString(5);
                    // What happened to the person says more about the scene than what they also saw in it.
                    if (role != null && (draft.role == null || draft.role != Episodes.Role.TARGET)) {
                        draft.role = Episodes.Role.valueOf(role);
                        draft.noticed = row.getBoolean(6);
                        draft.location = row.getString(7);
                    }
                }, person, moment.campaign(), operations, person.toString());
        jdbc.query("select operation_id, passage_locale, passages::text from narration_publication where campaign_id = ? and "
                + "operation_id = any(cast(? as uuid[]))",
                row -> {
                    var draft = drafts.get(row.getObject(1, UUID.class));
                    for (JsonNode passage : JSON.readTree(row.getString(3))) {
                        String text = SceneCard.line(passage.path("text").asString(""));
                        if (draft != null && text != null && person.toString().equals(passage.path("speakerActorId").asString(""))) {
                            draft.said = draft.said == null ? text : draft.said + " " + text;
                            draft.saidIn = SupportedLocale.fromTag(row.getString(2));
                        }
                    }
                }, moment.campaign(), operations);
        Map<UUID, String> names = KnownNames.of(jdbc, moment.campaign(), moment.player(), people);
        var memories = new ArrayList<Memory>();
        for (Candidate candidate : chosen) {
            Draft draft = drafts.get(candidate.operation());
            var happened = new ArrayList<String>();
            for (int index = 0; draft != null && index < draft.types.size(); index++) {
                String text = SceneCard.line(EventStatements.state(moment.locale(), draft.types.get(index), draft.versions.get(index),
                        draft.payloads.get(index), names).orElse(null));
                if (text != null) {
                    happened.add(text);
                }
            }
            if (!happened.isEmpty() && draft.role != null) {
                memories.add(new Memory(candidate.revision(), WorldClock.read(draft.seconds).day(), draft.location == null ? null
                        : content.text(moment.locale(), draft.location, "/name"), draft.role, draft.noticed,
                        String.join(" ", happened), draft.said, draft.saidIn));
            }
        }
        return memories;
    }

    /** A statement both have, with how the person holds it. */
    private record Held(String statement, SupportedLocale locale, Stance stance, double worth, long revision) {
    }

    /** Statements the person holds, or everybody knows, that share a telling word with what was said and that the player has too. */
    private List<PublicFact> beliefs(Moment moment, UUID person, String name, RecallReader.Cue cue) {
        if (cue.terms().length == 0) {
            return List.of();
        }
        var held = new ArrayList<Held>();
        jdbc.query("select c.statement, c.statement_locale, own.stance, c.established_revision, "
                + RecallReader.shared("to_tsvector(" + RecallReader.config("c.statement_locale") + ", c.statement)")
                + " from knowledge_claim c left join knowledge_belief own on own.campaign_id = c.campaign_id and own.claim_id = c.id "
                + "and own.holder_actor_id = ? and own.superseded_revision is null where c.campaign_id = ? and c.superseded_revision "
                + "is null and c.statement is not null and (c.disclosure = 'COMMON' or own.id is not null and exists (select 1 from "
                + "knowledge_belief p where p.campaign_id = c.campaign_id and p.claim_id = c.id and p.holder_actor_id = ? and "
                + "p.superseded_revision is null)) order by c.established_revision desc, c.id limit ?",
                row -> {
                    String statement = SceneCard.line(row.getString(1));
                    double worth = cue.worth().of(Set.of(RecallReader.strings(row.getArray(5))));
                    if (statement != null && worth > 0) {
                        String stance = row.getString(3);
                        held.add(new Held(statement, SupportedLocale.fromTag(row.getString(2)),
                                stance == null ? null : Stance.valueOf(stance), worth, row.getLong(4)));
                    }
                }, cue.terms(), person, moment.campaign(), moment.player(), MAX_ROWS);
        held.sort(Comparator.comparingDouble((Held one) -> -one.worth()).thenComparing(Comparator.comparingLong(Held::revision)
                .reversed()).thenComparing(Held::statement));
        var facts = new ArrayList<PublicFact>();
        for (Held one : held.subList(0, Math.min(held.size(), MAX_BELIEFS))) {
            facts.add(new PublicFact("belief." + (facts.size() + 1), Recall.held(one.stance(), SceneCard.shorten(name,
                    SceneCard.MAX_LABEL), moment.locale() == SupportedLocale.IT)
                    + SceneCard.foreign(new SceneCard.Text(one.statement(), one.locale()), moment.locale()) + ": \""
                    + SceneCard.shorten(one.statement(), SceneCard.MAX_TERMS) + "\"."));
        }
        return facts;
    }

    /**
     * What the player's character last did to the person, in the last seven days: a gift or a promise the engine saw kept is good, a
     * broken promise is not. A promise that only the character says is kept counts for nothing (ADR 0079), and so does a gift the person
     * did not like (P22.7-B): the deed before it still counts, so nothing unwelcome makes a broken promise forgotten.
     *
     * @param moment the commit being answered
     * @param person who answers
     * @return 1, 0 or -1
     */
    int lastDeed(Moment moment, UUID person) {
        return jdbc.queryForList("select e.event_type from actor_episode p join campaign_event e on e.campaign_id = p.campaign_id and "
                + "e.sequence = p.event_sequence where p.campaign_id = ? and p.actor_id = ? and p.role in ('TARGET', 'TOLD') and "
                + "p.episode_world_time >= ? and (e.event_type = 'ITEM_TRANSFERRED' and e.payload ->> 'fromActorId' = ? and "
                + "e.payload ->> 'reception' is distinct from 'disliked' or e.event_type in ('PROMISE_KEPT', 'PROMISE_BROKEN') and e.payload ->> 'debtorActorId' = ? and not (e.event_type = "
                + "'PROMISE_KEPT' and e.payload ->> 'basis' = 'word')) order by p.event_sequence desc limit 1", String.class,
                moment.campaign(), person, moment.worldSeconds() - FRESH_SECONDS, moment.player().toString(),
                moment.player().toString()).stream().findFirst().map(type -> type.equals("PROMISE_BROKEN") ? -1 : 1)
                        .orElse(0);
    }

    /**
     * What the player's character has not learned: statements only others hold, those of the person first, the words of promises
     * between others, and the facts of the adventure nobody has told it. Nothing of it is given to the person; it is only compared.
     *
     * @param moment the commit being answered
     * @param person who answers
     * @param facts the authored facts
     * @return the texts as they are written, the most important first
     */
    List<String> unlearned(Moment moment, UUID person, List<SceneTexts.Fact> facts) {
        var texts = new ArrayList<>(jdbc.queryForList("select u.words from (select c.statement as words, exists (select 1 from "
                + "knowledge_belief b where b.campaign_id = c.campaign_id and b.claim_id = c.id and b.holder_actor_id = ? and "
                + "b.superseded_revision is null) as own, c.established_revision as revision from knowledge_claim c where "
                + "c.campaign_id = ? and c.disclosure = 'HOLDERS' and c.superseded_revision is null and c.statement is not null and "
                + "not exists (select 1 from knowledge_belief b where b.campaign_id = c.campaign_id and b.claim_id = c.id and "
                + "b.holder_actor_id = ? and b.superseded_revision is null) "
                + "union all select m.terms, ? in (m.debtor_actor_id, m.creditor_actor_id), m.made_revision from actor_commitment m "
                + "where m.campaign_id = ? and m.disclosure = 'PARTIES' and ? not in (m.debtor_actor_id, m.creditor_actor_id)) u "
                + "order by u.own desc, u.revision desc, u.words", String.class, person, moment.campaign(), moment.player(), person,
                moment.campaign(), moment.player()));
        // Whoever has ever held a fact has read it, also one the owner has corrected since.
        var learned = new HashSet<>(jdbc.queryForList("select c.fact_ref from knowledge_claim c where c.campaign_id = ? and c.fact_ref "
                + "is not null and (c.disclosure = 'COMMON' or exists (select 1 from knowledge_belief b where b.campaign_id = "
                + "c.campaign_id and b.claim_id = c.id and b.holder_actor_id = ?))", String.class, moment.campaign(), moment.player()));
        facts.stream().filter(fact -> fact.ref() == null || !learned.contains(fact.ref())).map(SceneTexts.Fact::texts)
                .forEach(texts::addAll);
        return texts;
    }
}
