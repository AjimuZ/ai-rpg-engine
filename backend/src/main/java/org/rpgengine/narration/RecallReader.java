package org.rpgengine.narration;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentStatus;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.narration.Recall.Candidate;
import org.rpgengine.narration.Recall.Found;
import org.rpgengine.narration.Recall.Kind;
import org.rpgengine.narration.Recall.Memory;
import org.rpgengine.narration.Recall.Sentence;
import org.rpgengine.narration.Recall.Worth;
import org.rpgengine.narration.SceneCard.Person;
import org.rpgengine.narration.SceneReader.Moment;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds, inside the caller's snapshot, the earlier things that the player's words and the people involved call back (P22.3,
 * ADR 0074). Everything read is something the player's character already has:
 * <ul>
 *   <li>a scene is an earlier operation with public words of the player or a published narration, both already shown to them.
 *       A scene that established or taught a statement the owner has since corrected is left out, and so is one that was played
 *       before the correction and has words only the old wording had, and one of a romance while the player has turned romance
 *       off ({@link Romances#MAY_BE_TOLD});</li>
 *   <li>a promise is one the player is party to, open or ended;</li>
 *   <li>a fact is a current statement the player holds a belief about, told with that stance and never with its truth, or common
 *       knowledge;</li>
 *   <li>a sighting is the player's own last known place of a person, never the real one.</li>
 * </ul>
 * Beliefs of others, their promises, statements nobody told the player and {@code INTERNAL} events are not read. Of a scene it is
 * also said who of the people present now was there, by what they remember themselves (P22.6-B, ADR 0081). Nothing is written.
 *
 * <p>Words are compared in the stemmed form of the database's {@code english} and {@code italian} text search. The player's words
 * are stemmed in both, because a campaign can change language, and a function word of either language is no clue in any; every
 * stored text is stemmed in its own.
 */
final class RecallReader {
    /** Most of what the player said that is searched for. */
    static final int MAX_CUE = 1_000;
    /** Newest records examined of each kind that is not a scene. */
    private static final int MAX_ROWS = 500;
    /** Audit event of an owner correction, as {@code corrections.CanonCorrections} writes it. */
    private static final String CORRECTED = "CANON_CORRECTED";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;

    /** @param jdbc JDBC access joined to the caller's snapshot */
    RecallReader(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * A statement the owner has reworded, while its old wording stood.
     *
     * @param from commit that established the old wording
     * @param until commit of the correction
     * @param words what only the old wording has; every word of it when the new one is in another language
     * @param all whether a text repeats the old wording only with all these words, instead of with any of them
     */
    private record Reworded(long from, long until, Set<String> words, boolean all) {
        /** @return whether a text of this commit repeats the old wording */
        boolean repeated(long revision, Collection<String> text) {
            return revision >= from && revision < until && (all ? text.containsAll(words) : words.stream().anyMatch(text::contains));
        }
    }

    /** A person the player knows, with where they were last seen. */
    private record Known(UUID person, String name, String location, boolean reported, long seconds, Long absentSeconds) {
    }

    /**
     * Read and word the memories of one narration.
     *
     * @param moment what is narrated; its revision is the campaign's current one
     * @param words what the player said in it, or an empty text
     * @param involved everybody the narrated events name; the player among them is ignored
     * @param scene the scene card's content, whose people are present and whose promises are not told twice
     * @param content texts of the pinned revision, or null when they cannot be loaded
     * @return background facts, none when nothing relevant is found
     */
    List<PublicFact> read(Moment moment, String words, Collection<UUID> involved, SceneCard.Scene scene,
            SceneTexts.Content content) {
        String cue = SceneCard.line(words);
        String[] terms = cue == null ? new String[0]
                : terms(Recall.topic(SceneCard.shorten(cue, MAX_CUE), moment.locale()));
        var others = new LinkedHashSet<>(involved);
        others.remove(moment.player());
        if (terms.length == 0 && others.isEmpty()) {
            return List.of();
        }
        var known = known(moment);
        var names = new LinkedHashMap<UUID, String>();
        known.forEach(person -> names.put(person.person(), person.name()));
        Set<UUID> named = cue == null ? Set.of() : Recall.named(cue, names);
        var people = new LinkedHashSet<>(others);
        people.addAll(named);
        var met = met(moment, people);
        // Scenes nobody may go on from; those that repeat a corrected statement are added while the scenes are read.
        var withdrawn = withdrawn(moment);
        var scenes = scenes(moment, terms, met, withdrawn, 0, moment.revision() - Recall.FRESH);
        var worth = Worth.over(scenes.values());

        var ready = new HashMap<String, Memory>();
        var matches = new ArrayList<Candidate>();
        scenes.forEach((operation, found) -> {
            if (!found.clues().isEmpty() && !withdrawn.contains(operation)) {
                matches.add(new Candidate(Kind.SCENE, operation.toString(), found.revision(), found.clues()));
            }
        });
        var called = new ArrayList<Candidate>();
        var present = scene.people().stream().map(Person::actorId).collect(Collectors.toSet());
        for (Known person : known) {
            var place = !named.contains(person.person()) || present.contains(person.person()) || content == null ? null
                    : content.text(moment.locale(), person.location(), "/name");
            if (place != null) {
                called.add(new Candidate(Kind.SIGHTING, person.person().toString(), moment.revision(), Set.of()));
                ready.put(Kind.SIGHTING + ":" + person.person(), new Recall.Sighting(person.name(), place, day(person.seconds()),
                        person.reported(), person.absentSeconds() == null ? null : day(person.absentSeconds())));
            }
        }
        promises(moment, terms, others, people, scene.promises(), matches, called, ready);
        facts(moment, terms, matches, ready);
        lastMeeting(moment, others, scenes, met, withdrawn).ifPresent(called::add);

        var ordered = Recall.order(matches, called, worth);
        var memories = new ArrayList<Memory>();
        for (Candidate next : ordered.subList(0, Math.min(ordered.size(), Recall.MAX_MEMORIES))) {
            memories.add(next.kind() == Kind.SCENE ? scene(moment, UUID.fromString(next.key()), terms, scene.people())
                    : ready.get(next.kind() + ":" + next.key()));
        }
        return Recall.facts(moment.locale(), moment.playerName(), memories, ordered.size() > memories.size(), worth);
    }

    /**
     * What some words call back among all earlier scenes.
     *
     * @param terms the telling words, stemmed
     * @param scenes every earlier operation with something to quote and the words it shares, the latest commits included
     * @param worth what the words are worth
     * @param withdrawn operations nobody may go on from ({@link RecallReader#withdrawn(Moment, long, long)})
     */
    record Cue(String[] terms, Map<UUID, Found> scenes, Worth worth, Set<UUID> withdrawn) {
    }

    /**
     * Look some words up in every earlier scene, for the memory of one person (P22.6-C).
     *
     * @param moment the commit being answered
     * @param words what the player said in it
     * @return what they call back
     */
    Cue cue(Moment moment, String words) {
        String line = SceneCard.line(words);
        String[] terms = line == null ? new String[0]
                : terms(Recall.topic(SceneCard.shorten(line, MAX_CUE), moment.locale()));
        var withdrawn = withdrawn(moment);
        var scenes = scenes(moment, terms, Map.of(), withdrawn, 0, moment.revision() - 1);
        return new Cue(terms, scenes, Worth.over(scenes.values()), withdrawn);
    }

    /**
     * Find the operations that nobody may go on from, because the owner has corrected what they said or the player has turned romance
     * off and they belong to one.
     *
     * @param moment any commit of the campaign
     * @param from first commit whose words are read
     * @param until last commit whose words are read
     * @return operations that established or taught a corrected statement, those of a romance that may not be told, and those between
     *         the two commits that repeat a corrected statement
     */
    Set<UUID> withdrawn(Moment moment, long from, long until) {
        var withdrawn = withdrawn(moment);
        scenes(moment, new String[0], Map.of(), withdrawn, from, until);
        return withdrawn;
    }

    /**
     * The stemmed words of a text in both languages, without the function words of either: the English form of "come" would
     * otherwise turn an Italian question into a clue for every English text with that verb.
     */
    private String[] terms(String text) {
        return Objects.requireNonNull(jdbc.queryForObject("select coalesce(array_agg(distinct t.term), '{}') from "
                + "unnest(tsvector_to_array(to_tsvector('simple', cast(? as text)))) w(word) cross join lateral (select "
                + "tsvector_to_array(to_tsvector('english', w.word)) as english, "
                + "tsvector_to_array(to_tsvector('italian', w.word)) as italian) s cross join lateral "
                + "unnest(s.english || s.italian) t(term) where cardinality(s.english) > 0 and cardinality(s.italian) > 0",
                (row, index) -> strings(row.getArray(1)), text));
    }

    /** People the player has seen or heard of, the last seen first. */
    private List<Known> known(Moment moment) {
        var known = new ArrayList<Known>();
        jdbc.query("select s.subject_actor_id, actor_name_for(?, a), s.location_id, s.acquisition, s.observed_world_time, "
                + "s.absence_world_time from actor_sighting s join actor a on a.campaign_id = s.campaign_id and "
                + "a.id = s.subject_actor_id where s.campaign_id = ? and s.observer_actor_id = ? "
                + "order by s.observed_revision desc, s.subject_actor_id limit ?",
                row -> {
                    String name = SceneCard.line(row.getString(2));
                    long absent = row.getLong(6);
                    Long absentSeconds = row.wasNull() ? null : absent;
                    if (name != null) {
                        known.add(new Known(row.getObject(1, UUID.class), name, row.getString(3),
                                row.getString(4).equals("TOLD"), row.getLong(5), absentSeconds));
                    }
                }, moment.player(), moment.campaign(), moment.player(), MAX_ROWS);
        return known;
    }

    /**
     * Every scene with something to quote between two commits, with the terms it has and
     * the people it was with. The player's words carry no language, so they are read in the campaign's. A scene that repeats the
     * old wording of a corrected statement is added to {@code withdrawn}.
     */
    private Map<UUID, Found> scenes(Moment moment, String[] terms, Map<UUID, Map<UUID, Long>> met, Set<UUID> withdrawn,
            long from, long until) {
        var scenes = new LinkedHashMap<UUID, Found>();
        var clue = new HashSet<>(List.of(terms));
        var reworded = reworded(moment);
        var words = new LinkedHashSet<>(clue);
        reworded.forEach(statement -> words.addAll(statement.words()));
        String[] searched = words.toArray(new String[0]);
        jdbc.query("select n.operation_id, n.committed_revision, " + shared("jsonb_to_tsvector(" + config("n.passage_locale")
                        + ", jsonb_path_query_array(n.passages, '$[*].text'), '[\"string\"]')")
                + " from narration_publication n where n.campaign_id = ? and n.committed_revision between ? and ? union all "
                + "select e.operation_id, e.state_revision, " + shared("to_tsvector(" + config("?") + ", e.payload ->> 'text')")
                + " from campaign_event e where e.campaign_id = ? and e.state_revision between ? and ? and e.visibility = 'PUBLIC' "
                + "and e.event_type = 'SPEECH_DELIVERED'",
                row -> {
                    UUID operation = row.getObject(1, UUID.class);
                    long revision = row.getLong(2);
                    var clues = scenes.computeIfAbsent(operation, key -> {
                        var people = new HashSet<String>();
                        met.getOrDefault(key, Map.of()).keySet().forEach(person -> people.add(clue(person)));
                        return new Found(revision, people);
                    }).clues();
                    var text = Set.of(strings(row.getArray(3)));
                    text.stream().filter(clue::contains).forEach(clues::add);
                    if (reworded.stream().anyMatch(statement -> statement.repeated(revision, text))) {
                        withdrawn.add(operation);
                    }
                }, searched, moment.campaign(), from, until, moment.locale().tag(), searched, moment.campaign(), from, until);
        return scenes;
    }

    /**
     * Earlier operations that name any of the people in a public event, also as one among several targets or people of a moment, or let
     * them speak, with who and when.
     */
    private Map<UUID, Map<UUID, Long>> met(Moment moment, Set<UUID> people) {
        var met = new HashMap<UUID, Map<UUID, Long>>();
        if (people.isEmpty()) {
            return met;
        }
        String[] ids = people.stream().map(UUID::toString).toArray(String[]::new);
        jdbc.query("select e.operation_id, f.value, e.state_revision from campaign_event e cross join lateral "
                + "(select v.value from jsonb_each_text(e.payload) v union all select t.value from jsonb_array_elements_text(case "
                + "jsonb_typeof(e.payload -> 'targetActorIds') when 'array' then e.payload -> 'targetActorIds' else '[]'::jsonb "
                + "end) t(value) union all select w.value from jsonb_array_elements_text(case jsonb_typeof(e.payload -> 'withActorIds') "
                + "when 'array' then e.payload -> 'withActorIds' else '[]'::jsonb end) w(value)) f "
                + "where e.campaign_id = ? and e.state_revision < ? and e.visibility = 'PUBLIC' "
                + "and f.value = any(cast(? as text[])) union select n.operation_id, p.value ->> 'speakerActorId', "
                + "n.committed_revision from narration_publication n cross join lateral jsonb_array_elements(n.passages) p "
                + "where n.campaign_id = ? and n.committed_revision < ? and p.value ->> 'speakerActorId' = "
                + "any(cast(? as text[]))",
                row -> {
                    met.computeIfAbsent(row.getObject(1, UUID.class), operation -> new HashMap<>())
                            .put(UUID.fromString(row.getString(2)), row.getLong(3));
                }, moment.campaign(), moment.revision(), ids, moment.campaign(), moment.revision(), ids);
        return met;
    }

    /**
     * Operations that established a statement the owner has since corrected, or that taught it to the player, and those with an event of a
     * romance that may not be told now.
     */
    private Set<UUID> withdrawn(Moment moment) {
        return new HashSet<>(jdbc.queryForList("select e.operation_id from campaign_event e where e.campaign_id = ? and e.visibility = "
                + "'PUBLIC' and e.operation_id is not null and not " + Romances.MAY_BE_TOLD + " union select e.operation_id from "
                + "knowledge_claim s join campaign_event f on "
                + "f.campaign_id = s.campaign_id and f.sequence = s.established_event_sequence and f.event_type = ? "
                + "join knowledge_claim c on c.campaign_id = s.campaign_id and c.id = s.supersedes join campaign_event e on "
                + "e.campaign_id = c.campaign_id and (e.sequence = c.established_event_sequence or e.sequence in (select "
                + "b.learned_event_sequence from knowledge_belief b where b.campaign_id = c.campaign_id and b.claim_id = c.id "
                + "and b.holder_actor_id = ?)) where s.campaign_id = ?", UUID.class, moment.campaign(), CORRECTED, moment.player(),
                moment.campaign()));
    }

    /** Every statement whose wording the owner corrected, with what only the old wording has. */
    private List<Reworded> reworded(Moment moment) {
        String old = "tsvector_to_array(to_tsvector(" + config("c.statement_locale") + ", c.statement))";
        String corrected = "tsvector_to_array(to_tsvector(" + config("s.statement_locale") + ", s.statement))";
        return jdbc.query("select c.established_revision, s.established_revision, c.statement_locale <> s.statement_locale, "
                + "array(select unnest(" + old + ") except select unnest(case when c.statement_locale = s.statement_locale then "
                + corrected + " else '{}'::text[] end)) from knowledge_claim s join campaign_event f on f.campaign_id = "
                + "s.campaign_id and f.sequence = s.established_event_sequence and f.event_type = ? join knowledge_claim c on "
                + "c.campaign_id = s.campaign_id and c.id = s.supersedes where s.campaign_id = ? and c.statement is not null and "
                + "s.statement is not null",
                (row, index) -> new Reworded(row.getLong(1), row.getLong(2), Set.of(strings(row.getArray(4))),
                        row.getBoolean(3)), CORRECTED, moment.campaign())
                .stream().filter(statement -> !statement.words().isEmpty()).toList();
    }

    /**
     * Promises of the player that share a clue, and the newest broken one with somebody the events name, which needs none.
     * An open promise the scene card already tells is left out, and so is one that ends in the narrated commit, whose event tells it.
     */
    private void promises(Moment moment, String[] terms, Set<UUID> involved, Set<UUID> people,
            List<SceneCard.Promise> told, List<Candidate> matches, List<Candidate> called, Map<String, Memory> ready) {
        jdbc.query("select c.id, c.kind, c.debtor_actor_id, actor_name_for(?, d), c.creditor_actor_id, "
                + "actor_name_for(?, r), c.terms, c.terms_locale, c.status, c.made_revision, c.made_world_time, "
                + "c.resolved_world_time, "
                + shared("to_tsvector(" + config("c.terms_locale") + ", c.terms)") + " from actor_commitment c join actor d on "
                + "d.campaign_id = c.campaign_id and d.id = c.debtor_actor_id join actor r on r.campaign_id = c.campaign_id "
                + "and r.id = c.creditor_actor_id where c.campaign_id = ? and (c.debtor_actor_id = ? or "
                + "c.creditor_actor_id = ?) and c.resolved_revision is distinct from ? order by c.made_revision desc, c.id limit ?",
                row -> {
                    UUID debtor = row.getObject(3, UUID.class);
                    UUID creditor = row.getObject(5, UUID.class);
                    UUID other = debtor.equals(moment.player()) ? creditor : debtor;
                    String debtorName = SceneCard.line(row.getString(4));
                    String creditorName = SceneCard.line(row.getString(6));
                    String text = SceneCard.line(row.getString(7));
                    var status = CommitmentStatus.valueOf(row.getString(9));
                    if (debtorName == null || creditorName == null || text == null || status == CommitmentStatus.OPEN
                            && told.stream().anyMatch(open -> open.debtorId().equals(debtor)
                                    && open.creditorId().equals(creditor) && open.terms().value().equals(text))) {
                        return;
                    }
                    String id = row.getString(1);
                    long ended = row.getLong(12);
                    Long endedDay = row.wasNull() ? null : day(ended);
                    var clues = new HashSet<>(List.of(strings(row.getArray(13))));
                    if (people.contains(other)) {
                        clues.add(clue(other));
                    }
                    var candidate = new Candidate(Kind.PROMISE, id, row.getLong(10), clues);
                    if (!clues.isEmpty()) {
                        matches.add(candidate);
                    }
                    if (status == CommitmentStatus.BROKEN && involved.contains(other)
                            && called.stream().noneMatch(earlier -> earlier.kind() == Kind.PROMISE)) {
                        called.add(candidate);
                    }
                    ready.put(Kind.PROMISE + ":" + id, new Recall.Promise(day(row.getLong(11)),
                            CommitmentKind.valueOf(row.getString(2)), debtorName, creditorName,
                            new SceneCard.Text(text, SupportedLocale.fromTag(row.getString(8))), status, endedDay));
                }, moment.player(), moment.player(), terms, moment.campaign(), moment.player(), moment.player(), moment.revision(),
                        MAX_ROWS);
    }

    /** Current statements the player holds or everybody knows that share a word. */
    private void facts(Moment moment, String[] terms, List<Candidate> matches, Map<String, Memory> ready) {
        if (terms.length == 0) {
            return;
        }
        jdbc.query("select c.id, c.statement, c.statement_locale, b.stance, c.established_revision, "
                + shared("to_tsvector(" + config("c.statement_locale") + ", c.statement)") + " from knowledge_claim c left join "
                + "knowledge_belief b on b.campaign_id = c.campaign_id and b.claim_id = c.id and b.holder_actor_id = ? and "
                + "b.superseded_revision is null where c.campaign_id = ? and c.superseded_revision is null and c.statement is "
                + "not null and (c.disclosure = 'COMMON' or b.id is not null) order by c.established_revision desc, c.id "
                + "limit ?",
                row -> {
                    String statement = SceneCard.line(row.getString(2));
                    var words = Set.of(strings(row.getArray(6)));
                    if (statement == null || words.isEmpty()) {
                        return;
                    }
                    String id = row.getString(1);
                    String stance = row.getString(4);
                    matches.add(new Candidate(Kind.FACT, id, row.getLong(5), words));
                    ready.put(Kind.FACT + ":" + id, new Recall.Fact(stance == null ? null : Stance.valueOf(stance),
                            new SceneCard.Text(statement, SupportedLocale.fromTag(row.getString(3)))));
                }, terms, moment.player(), moment.campaign(), MAX_ROWS);
    }

    /** The last scene with somebody the events name whom the player has not met in the latest commits: the newest of them. */
    private static Optional<Candidate> lastMeeting(Moment moment, Set<UUID> involved, Map<UUID, Found> scenes,
            Map<UUID, Map<UUID, Long>> met, Set<UUID> withdrawn) {
        Candidate newest = null;
        for (UUID person : involved) {
            long last = met.values().stream().map(people -> people.get(person)).filter(Objects::nonNull)
                    .mapToLong(Long::longValue).max().orElse(Long.MAX_VALUE);
            if (last > moment.revision() - Recall.FRESH) {
                continue;
            }
            for (var meeting : met.entrySet()) {
                Found found = scenes.get(meeting.getKey());
                if (found != null && meeting.getValue().containsKey(person) && !withdrawn.contains(meeting.getKey())
                        && (newest == null || found.revision() > newest.revision())) {
                    newest = new Candidate(Kind.SCENE, meeting.getKey().toString(), found.revision(), found.clues());
                }
            }
        }
        return Optional.ofNullable(newest);
    }

    /** Load one scene to quote: what the player said, whom to, who else was there and what was told. */
    private Memory scene(Moment moment, UUID operation, String[] terms, List<Person> present) {
        long[] seconds = {0};
        String[] speech = {null, null};
        UUID[] listener = {null};
        jdbc.query("select e.world_time_seconds, e.event_type, actor_name_for(?, a), e.payload ->> 'text', a.id from campaign_event e "
                + "left join actor a on a.campaign_id = e.campaign_id and a.id::text = e.payload ->> 'recipientActorId' "
                + "where e.campaign_id = ? and e.operation_id = ? and e.visibility = 'PUBLIC' order by e.sequence desc",
                row -> {
                    seconds[0] = row.getLong(1);
                    if (row.getString(2).equals("SPEECH_DELIVERED")) {
                        speech[0] = SceneCard.line(row.getString(3));
                        speech[1] = SceneCard.line(row.getString(4));
                        listener[0] = row.getObject(5, UUID.class);
                    }
                }, moment.player(), moment.campaign(), operation);
        var said = Recall.sentences(speech[1]);
        var speakers = new ArrayList<String>();
        var told = new ArrayList<String>();
        SupportedLocale[] toldIn = {null};
        jdbc.query("select passage_locale, passages::text from narration_publication where campaign_id = ? and "
                + "operation_id = ?",
                row -> {
                    toldIn[0] = SupportedLocale.fromTag(row.getString(1));
                    for (JsonNode passage : JSON.readTree(row.getString(2))) {
                        String speaker = passage.path("speakerName").isString()
                                ? SceneCard.line(passage.path("speakerName").asString()) : null;
                        for (String sentence : Recall.sentences(SceneCard.line(passage.path("text").asString()))) {
                            speakers.add(speaker);
                            told.add(sentence);
                        }
                    }
                }, moment.campaign(), operation);
        return new Recall.Scene(day(seconds[0]), speech[0], there(moment, operation, listener[0], present),
                sentences(said, Collections.nCopies(said.size(), null), moment.locale(), terms),
                sentences(told, speakers, toldIn[0], terms), toldIn[0]);
    }

    /**
     * Who of the people present now was part of an earlier scene or saw it, by their own memories, as far as the player's character
     * noticed them then. Nobody else is named: they were elsewhere, they were hidden, or the scene is older than the memories.
     */
    private List<String> there(Moment moment, UUID operation, UUID listener, List<Person> present) {
        if (present.isEmpty()) {
            return List.of();
        }
        var remember = new HashSet<>(jdbc.queryForList("select p.actor_id from actor_episode p join campaign_event e on "
                + "e.campaign_id = p.campaign_id and e.sequence = p.event_sequence where p.campaign_id = ? and p.actor_id = "
                + "any(cast(? as uuid[])) and p.noticed and e.operation_id = ?", UUID.class, moment.campaign(),
                present.stream().map(person -> person.actorId().toString()).toArray(String[]::new), operation));
        return present.stream().filter(person -> remember.contains(person.actorId()) && !person.actorId().equals(listener))
                .map(Person::name).toList();
    }

    /** Give each sentence its speaker and the terms it has. */
    private List<Sentence> sentences(List<String> texts, List<String> speakers, SupportedLocale locale, String[] terms) {
        if (texts.isEmpty()) {
            return List.of();
        }
        var words = jdbc.query("select " + shared("to_tsvector(" + config("?") + ", s.sentence)") + " from "
                + "unnest(cast(? as text[])) with ordinality s(sentence, ord) order by s.ord",
                (row, index) -> Set.of(strings(row.getArray(1))), locale.tag(), terms, texts.toArray(new String[0]));
        var sentences = new ArrayList<Sentence>();
        for (int index = 0; index < texts.size(); index++) {
            sentences.add(new Sentence(speakers.get(index), texts.get(index), words.get(index)));
        }
        return sentences;
    }

    /** @return the clue that stands for a person */
    private static String clue(UUID person) {
        return Recall.PERSON + person;
    }

    /** @return SQL for the terms (one text array parameter, after those of the document) that a search document has */
    static String shared(String document) {
        return "array(select w.term from unnest(tsvector_to_array(" + document + ")) w(term) where w.term = "
                + "any(cast(? as text[])))";
    }

    /** @return SQL choosing the stemming of a language expression */
    static String config(String language) {
        return "case " + language + " when 'it' then 'italian'::regconfig else 'english'::regconfig end";
    }

    /** Read a text array without duplicates. */
    static String[] strings(Array array) throws SQLException {
        return Arrays.stream((String[]) array.getArray()).distinct().toArray(String[]::new);
    }

    /** @return the world day of a clock reading */
    private static long day(long seconds) {
        return WorldClock.read(seconds).day();
    }
}
