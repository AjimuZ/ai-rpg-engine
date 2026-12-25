package org.rpgengine.panels;

import java.text.Collator;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.rpgengine.knowledge.KnowledgeLedger;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The in-game book of one campaign (P22.9, ADR 0087): an index and one page for each place, thing, quest and adversary the player's
 * character knows, and the chronicle of what happened.
 *
 * <p><b>It fills itself.</b> Every page is read from rows that play has stored: visits and moves, held and passed on items, quest states,
 * fights with their participants, public events and the story published about them. No model writes it, nobody has to keep it, and a
 * campaign begun before the book existed has one too.
 *
 * <p><b>Known first, then anything else.</b> The entries the character knows are decided before the words of a search, the order, the
 * count and the cursor are applied to them. So nothing unknown leaves an empty line, changes a count or answers a search, and the page of
 * something unknown is as absent as the page of something that does not exist. What counts as known is said at each reader below.
 *
 * <p><b>Consistency.</b> Like {@link PlayPanels}, everything is read in one read-only repeatable-read snapshot after the owner, adventure
 * and campaign scope is authorized, texts come only from public pack text, and nothing is written, drawn or advanced.
 *
 * <p><b>Bounds.</b> An index and the events of a page come in parts of at most {@value #MAX_PART} with a cursor; the past is examined at
 * most {@value Chronicle#MAX_SCAN} events at a time.
 */
@Service
public class Book {
    /** Most entries or events one part holds. */
    public static final int MAX_PART = 100;
    /** Size of a part when the caller names none. */
    public static final int DEFAULT_PART = 25;
    /** Longest search. */
    public static final int MAX_QUERY = 100;
    /** Most events of one turn; a longer turn says that some are missing. */
    static final int MAX_TURN = 500;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** Events that give the player an item, take one away or use one. */
    private static final String[] ITEM_EVENTS = {"ITEM_CREATED", "ITEM_TRANSFERRED", "GIFT_DECLINED", "ITEM_TRADED", "ITEM_USED",
            "ITEM_EQUIPPED", "ITEM_UNEQUIPPED", "COMBAT_ITEM_USED", "ITEM_READIED"};
    /** Whether the player's character, the next parameter, took part in such an event. */
    private static final String MINE = "? in (e.payload ->> 'actorId', e.payload ->> 'counterpartyActorId', "
            + "e.payload ->> 'recipientActorId', e.payload ->> 'fromActorId', e.payload ->> 'toActorId')";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate snapshot;
    private final PanelContents contents;
    private final PlayPanels panels;
    private final Chronicle chronicle;

    /** The parts of the book. */
    public enum Section {
        /** Places the character has been to, knows the way to or was told about. */
        PLACES,
        /** Things the character holds or has held. */
        THINGS,
        /** Quests the character has discovered. */
        QUESTS,
        /** Opponents the character has fought. */
        ADVERSARIES,
        /** What happened, event by event. */
        CHRONICLE;

        /** @return the public spelling */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }

        /**
         * Read a public spelling.
         *
         * @param wire text of a request
         * @return the section, or empty for anything else
         */
        public static Optional<Section> of(String wire) {
            return Arrays.stream(values()).filter(section -> section.wire().equals(wire)).findFirst();
        }
    }

    /**
     * @param jdbc storage
     * @param manager transaction manager
     * @param contents pinned content cache
     * @param panels reader of the quests a player may see
     */
    Book(JdbcTemplate jdbc, PlatformTransactionManager manager, PanelContents contents, PlayPanels panels) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.contents = Objects.requireNonNull(contents, "contents");
        this.panels = Objects.requireNonNull(panels, "panels");
        chronicle = new Chronicle(jdbc);
        snapshot = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        snapshot.setTimeout(30);
    }

    /**
     * Read one part of a section's index.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param section which index
     * @param query words every listed entry must contain, whatever their case and accents; blank lists everything
     * @param cursor {@link Index#next} of the part before, or null for the first
     * @param limit most entries, 1 to {@value #MAX_PART}
     * @return the part
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalArgumentException for an invalid query, cursor or limit
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Index index(UUID owner, UUID adventure, UUID campaign, Section section, String query, Long cursor, int limit) {
        Objects.requireNonNull(section, "section");
        String asked = query == null ? "" : query.strip();
        bounded(cursor, limit);
        if (asked.length() > MAX_QUERY) {
            throw new IllegalArgumentException("the search is too long");
        }
        return within(owner, adventure, campaign, head -> {
            var search = new Search(asked);
            if (section == Section.CHRONICLE) {
                var part = chronicle.read(head.teller(), cursor, limit, Chronicle.Only.ALL,
                        line -> search.finds(List.of(line.statement(), title(head, head.journey().at(line.sequence())))));
                return new Index(head.scope(), head.locale().tag(), head.content() != null, section.wire(), null, List.of(),
                        events(head, part.lines()), part.nextBefore());
            }
            var known = known(head, section).stream().filter(entry -> search.finds(entry.words())).toList();
            int from = (int) Math.min(cursor == null ? 0 : cursor, known.size());
            int to = Math.min(from + limit, known.size());
            return new Index(head.scope(), head.locale().tag(), head.content() != null, section.wire(), known.size(),
                    known.subList(from, to).stream().map(Known::entry).toList(), List.of(), to < known.size() ? (long) to : null);
        });
    }

    /**
     * Read one page.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param section which part of the book
     * @param ref {@link Entry#ref} of an entry, or the sequence of an event for the {@linkplain Section#CHRONICLE chronicle}
     * @param before {@link Page#nextBefore} of the page read before, for its older events, or null
     * @param limit most events, 1 to {@value #MAX_PART}
     * @return the page, or empty when the character does not know of such a thing
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalArgumentException for an invalid cursor or limit
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Optional<Page> page(UUID owner, UUID adventure, UUID campaign, Section section, String ref, Long before, int limit) {
        Objects.requireNonNull(section, "section");
        Objects.requireNonNull(ref, "ref");
        bounded(before, limit);
        return within(owner, adventure, campaign, head -> {
            if (section == Section.CHRONICLE) {
                return turn(head, ref);
            }
            var known = known(head, section);
            return known.stream().filter(entry -> entry.entry().ref().equals(ref)).findFirst().map(entry -> switch (section) {
                case PLACES -> place(head, entry.entry(), known, before, limit);
                case THINGS -> thing(head, entry.entry(), before, limit);
                case QUESTS -> quest(head, entry, before, limit);
                case ADVERSARIES -> adversary(head, entry.entry());
                case CHRONICLE -> throw new IllegalStateException("the chronicle has turns");
            });
        });
    }

    /** Authorize the scope and read in one snapshot; the pinned pack is loaded before it, as {@link PlayPanels} does. */
    private <T> T within(UUID owner, UUID adventure, UUID campaign, Function<Head, T> read) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(adventure, "adventure");
        Objects.requireNonNull(campaign, "campaign");
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("the book requires an independent snapshot");
        }
        var pinned = jdbc.query("select c.content_revision_id from campaign c join adventure_workspace w on w.id = c.adventure_id "
                + "where c.id = ? and c.adventure_id = ? and w.owner_id = ?", (row, index) -> row.getObject(1, UUID.class), campaign,
                adventure, owner);
        if (pinned.isEmpty()) {
            throw new PlayPanels.ScopeUnavailable();
        }
        PanelContent content = contents.load(adventure, pinned.getFirst()).orElse(null);
        return Objects.requireNonNull(snapshot.execute(status -> {
            jdbc.execute("set local statement_timeout = '10s'");
            var heads = jdbc.query("select c.content_revision_id, c.state_revision, coalesce(p.narrative_locale, w.source_locale), a.id, "
                    + "a.display_name, a.location_id from campaign c join adventure_workspace w on w.id = c.adventure_id left join "
                    + "presentation_campaign_settings p on p.campaign_id = c.id left join campaign_creation cc on cc.campaign_id = c.id "
                    + "and cc.adventure_id = c.adventure_id left join actor a on a.campaign_id = c.id and a.id = cc.actor_id where c.id = ? "
                    + "and c.adventure_id = ? and w.owner_id = ?", (row, index) -> new Head(new PlayPanels.Scope(adventure, campaign,
                            row.getObject(1, UUID.class), row.getLong(2)), SupportedLocale.fromTag(row.getString(3)), content,
                            row.getObject(4, UUID.class), row.getString(5), row.getString(6), null), campaign, adventure, owner);
            if (heads.isEmpty()) {
                throw new PlayPanels.ScopeUnavailable();
            }
            return read.apply(heads.getFirst().travelled(journey(heads.getFirst())));
        }));
    }

    private static void bounded(Long cursor, int limit) {
        if (limit < 1 || limit > MAX_PART || cursor != null && cursor < 1) {
            throw new IllegalArgumentException("invalid part of the book");
        }
    }

    /** What the character knows of a section, in the order it is listed; a campaign without a player's character has no entries. */
    private List<Known> known(Head head, Section section) {
        if (head.player() == null) {
            return List.of();
        }
        var entries = switch (section) {
            case PLACES -> places(head);
            case THINGS -> things(head);
            case QUESTS -> quests(head);
            case ADVERSARIES -> adversaries(head);
            case CHRONICLE -> throw new IllegalStateException("the chronicle has no entries");
        };
        var alphabet = Collator.getInstance(Locale.forLanguageTag(head.locale().tag()));
        return entries.stream().sorted(Comparator.comparingInt(Known::rank).thenComparing(Known::title, alphabet)
                .thenComparing(entry -> entry.entry().ref())).toList();
    }

    // Places.

    /**
     * The places the character knows: those they have been to, those an open way leads to from there, those they were told exist, and
     * those somebody told them something about. A place the pack keeps secret is known only once the character has been there or its
     * existence was revealed to them; a rumor about it, or a secret way to it, is not enough.
     */
    private List<Known> places(Head head) {
        var journey = head.journey();
        var known = new LinkedHashMap<String, PlaceState>();
        for (String place : journey.visited()) {
            known.put(place, place.equals(head.here()) ? PlaceState.HERE : PlaceState.VISITED);
        }
        var revealed = KnowledgeLedger.revealedPlaces(jdbc, head.campaign(), head.player());
        Predicate<String> told = place -> head.place(place) != null && (head.place(place).disclosed() || revealed.contains(place));
        for (String place : journey.visited()) {
            if (head.place(place) != null) {
                head.place(place).routes().keySet().stream().filter(told)
                        .forEach(next -> known.putIfAbsent(next, PlaceState.REACHABLE));
            }
        }
        revealed.stream().filter(told).forEach(place -> known.putIfAbsent(place, PlaceState.HEARD));
        jdbc.queryForList("select substr(c.subject_ref, 10) from knowledge_belief b join knowledge_claim c on c.campaign_id = "
                + "b.campaign_id and c.id = b.claim_id where b.campaign_id = ? and b.holder_actor_id = ? and b.superseded_revision is null "
                + "and c.superseded_revision is null and c.subject_ref like 'location:%' union select s.location_id from actor_sighting s "
                + "where s.campaign_id = ? and s.observer_actor_id = ?", String.class, head.campaign(), head.player(), head.campaign(),
                head.player()).stream().filter(told).forEach(place -> known.putIfAbsent(place, PlaceState.HEARD));
        return known.entrySet().stream().map(place -> {
            var name = head.text(place.getKey(), "/name");
            var visit = journey.visit(place.getKey());
            return new Known(place.getValue().ordinal(), new Entry(place.getKey(), name, place.getValue().wire(),
                    visit == null ? null : PlayPanels.Clock.at(visit.last())),
                    words(place.getKey(), name, head.text(place.getKey(), "/description")), null);
        }).toList();
    }

    /** The page of a place: when the character was there, where the ways lead that they know, and what happened there. */
    private Page place(Head head, Entry entry, List<Known> places, Long before, int limit) {
        var journey = head.journey();
        var ways = new ArrayList<Way>();
        boolean been = journey.visited().contains(entry.ref());
        for (Known known : places) {
            String other = known.entry().ref();
            // From where the character has been they know the ways out; to a place they have not seen they know the ways that lead there.
            var from = head.place(been ? entry.ref() : other);
            Long seconds = from == null || !been && !journey.visited().contains(other) ? null
                    : from.routes().get(been ? other : entry.ref());
            if (seconds != null) {
                ways.add(new Way(new Link(other, known.entry().name()), seconds));
            }
        }
        var visit = journey.visit(entry.ref());
        // What happened while the character was there, one range of events for each stay.
        var stays = journey.stays(entry.ref());
        var only = new Chronicle.Only("exists(select 1 from unnest(cast(? as bigint[]), cast(? as bigint[])) stay(arrived, departed) where "
                + "e.sequence >= stay.arrived and e.sequence < stay.departed)", List.of(stays.stream().map(stay -> stay[0])
                        .toArray(Long[]::new), stays.stream().map(stay -> stay[1]).toArray(Long[]::new)));
        var part = stays.isEmpty() ? new Chronicle.Part(List.of(), null)
                : chronicle.read(head.teller(), before, limit, only, line -> true);
        return page(head, Section.PLACES, entry, head.text(entry.ref(), "/description"), part)
                .with(new PlaceFacts(visit == null ? null : PlayPanels.Clock.at(visit.first()),
                        visit == null ? null : PlayPanels.Clock.at(visit.last()), visit == null ? 0 : visit.times(), List.copyOf(ways)));
    }

    /** Where the player's character has been, from their own moves, the recorded visits and where they are now. */
    private Journey journey(Head head) {
        if (head.player() == null) {
            return new Journey(null, List.of(), List.of());
        }
        var moves = jdbc.query("select sequence, world_time_seconds, payload ->> 'from', payload ->> 'to' from campaign_event where "
                + "campaign_id = ? and event_type = 'ACTOR_MOVED' and visibility = 'PUBLIC' and state_revision <= ? and payload ->> "
                + "'actorId' = ? order by sequence", (row, index) -> new Move(row.getLong(1), row.getLong(2), row.getString(3),
                        row.getString(4)), head.campaign(), head.revision(), head.player().toString());
        String start = moves.isEmpty() ? head.here() : moves.getFirst().from();
        var recorded = jdbc.queryForList("select location_id from location_visit where campaign_id = ? and actor_id = ? and "
                + "first_revision <= ? order by first_revision, location_id", String.class, head.campaign(), head.player(),
                head.revision());
        return new Journey(start, moves, Stream.of(Stream.ofNullable(start), moves.stream().map(Move::to), recorded.stream(),
                Stream.ofNullable(head.here())).flatMap(places -> places).filter(Objects::nonNull).distinct().toList());
    }

    /** What the character has to do with a place, the closest first. */
    private enum PlaceState {
        /** They are there. */
        HERE,
        /** They have been there. */
        VISITED,
        /** They know a way there. */
        REACHABLE,
        /** They were told about it. */
        HEARD;

        private String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** One arrival. */
    private record Move(long sequence, long seconds, String from, String to) { }

    /** When somebody first and last came to a place, and how often. */
    private record Visit(long first, long last, int times) { }

    /** Where the character began, how they moved, and every place they have been to. */
    private record Journey(String start, List<Move> moves, List<String> visited) {
        /** @return where the character was when this event happened, or null; the event of a move is in the place it leads to */
        String at(long sequence) {
            int low = 0;
            int high = moves.size();
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (moves.get(middle).sequence() <= sequence) {
                    low = middle + 1;
                } else {
                    high = middle;
                }
            }
            return low == 0 ? start : moves.get(low - 1).to();
        }

        /** @return the visits to a place, or null when none is on record; a journey begins with the first one */
        Visit visit(String place) {
            boolean begun = place.equals(start);
            var arrivals = moves.stream().filter(move -> move.to().equals(place)).toList();
            return !begun && arrivals.isEmpty() ? null : new Visit(begun ? 0 : arrivals.getFirst().seconds(),
                    arrivals.isEmpty() ? 0 : arrivals.getLast().seconds(), arrivals.size() + (begun ? 1 : 0));
        }

        /** @return for each stay the first event in the place and the first one after it */
        List<long[]> stays(String place) {
            var stays = new ArrayList<long[]>();
            String at = start;
            long since = 0;
            for (Move move : moves) {
                if (place.equals(at)) {
                    stays.add(new long[] {since, move.sequence()});
                }
                at = move.to();
                since = move.sequence();
            }
            if (place.equals(at)) {
                stays.add(new long[] {since, Long.MAX_VALUE});
            }
            return stays;
        }
    }

    // Things.

    /** The kinds of item the character holds, and those a public event shows they gave, received, used, wore, traded or were refused. */
    private List<Known> things(Head head) {
        var held = held(head);
        var seen = new LinkedHashMap<String, Long>();
        jdbc.query("select i.item, min(e.world_time_seconds) from campaign_event e cross join lateral (select e.payload ->> 'definitionId' "
                + "as item union all select line ->> 'definitionId' from jsonb_array_elements(coalesce(e.payload -> 'offered', "
                + "'[]'::jsonb) || coalesce(e.payload -> 'requested', '[]'::jsonb)) line) i where e.campaign_id = ? and e.visibility = "
                + "'PUBLIC' and e.state_revision <= ? and e.event_type = any(cast(? as text[])) and " + MINE + " and i.item is not null "
                + "group by i.item order by i.item", row -> {
                    seen.put(row.getString(1), row.getLong(2));
                }, head.campaign(), head.revision(), ITEM_EVENTS, head.player().toString());
        held.keySet().forEach(item -> seen.putIfAbsent(item, null));
        return seen.entrySet().stream().map(item -> {
            boolean carried = held.containsKey(item.getKey());
            var name = head.text(item.getKey(), "/name");
            return new Known(carried ? 0 : 1, new Entry(item.getKey(), name, carried ? "carried" : "past",
                    item.getValue() == null ? null : PlayPanels.Clock.at(item.getValue())),
                    words(item.getKey(), name, head.text(item.getKey(), "/description"), head.text(item.getKey(), "/appearance/summary")),
                    null);
        }).toList();
    }

    /** The page of an item: how many there are, how rare it is, and every public event that concerns it. */
    private Page thing(Head head, Entry entry, Long before, int limit) {
        var rules = head.content() == null ? null : head.content().characters().items().get(entry.ref());
        String rarity = rules == null ? null : rules.rarity();
        String line = JSON.writeValueAsString(List.of(Map.of("definitionId", entry.ref())));
        var part = chronicle.read(head.teller(), before, limit, new Chronicle.Only("e.event_type = any(cast(? as text[])) and " + MINE
                + " and (e.payload ->> 'definitionId' = ? or e.payload -> 'offered' @> cast(? as jsonb) or e.payload -> 'requested' @> "
                + "cast(? as jsonb))", List.of(ITEM_EVENTS, head.player().toString(), entry.ref(), line, line)), found -> true);
        return page(head, Section.THINGS, entry, head.text(entry.ref(), "/description"), part).with(new ThingFacts(
                held(head).getOrDefault(entry.ref(), 0L), head.text(entry.ref(), "/appearance/summary"), rarity,
                rarity == null ? null : head.content().nested(head.locale(), "tiers", rarity).orElse(null)));
    }

    /** How many of each item the character holds now. */
    private Map<String, Long> held(Head head) {
        var held = new LinkedHashMap<String, Long>();
        jdbc.query("select definition_id, sum(quantity) from item_instance where campaign_id = ? and actor_id = ? group by definition_id "
                + "order by definition_id", row -> {
                    held.put(row.getString(1), row.getLong(2));
                }, head.campaign(), head.player());
        return held;
    }

    // Quests.

    /** The quests the panels list, by the same rule: discovered ones, and a hidden one only after it has ended. */
    private List<Known> quests(Head head) {
        var order = List.of(QuestStatus.ACTIVE.wire(), QuestStatus.AVAILABLE.wire(), QuestStatus.SUSPENDED.wire(),
                QuestStatus.COMPLETED.wire(), QuestStatus.FAILED.wire());
        return panels.quests(head.campaign(), head.content(), head.locale(), head.revision()).stream().map(quest -> {
            var texts = new ArrayList<PlayPanels.Text>();
            texts.add(quest.summary());
            quest.objectives().forEach(objective -> texts.add(objective.description()));
            if (quest.outcome() != null) {
                texts.add(quest.outcome().description());
            }
            return new Known(order.indexOf(quest.status()), new Entry(quest.id(), quest.name(), quest.status(), null),
                    words(quest.id(), quest.name(), texts.toArray(PlayPanels.Text[]::new)), quest);
        }).toList();
    }

    /** The page of a quest: what the panels say of it, and its public events. */
    private Page quest(Head head, Known known, Long before, int limit) {
        var part = chronicle.read(head.teller(), before, limit, new Chronicle.Only("e.payload ->> 'questId' = ?",
                List.of(known.entry().ref())), line -> true);
        return page(head, Section.QUESTS, known.entry(), known.quest().summary(), part).with(known.quest());
    }

    // Adversaries.

    /** The hostile participants of the fights the character was in; entering a fight shows them all. */
    private List<Known> adversaries(Head head) {
        var meetings = new LinkedHashMap<String, List<Meeting>>();
        meetings(head).forEach(met -> meetings.computeIfAbsent(met.adversary(), ref -> new ArrayList<>()).add(met.meeting()));
        return meetings.entrySet().stream().map(met -> {
            int split = met.getKey().lastIndexOf('/');
            String fight = met.getKey().substring(0, split);
            String field = "/participants/" + met.getKey().substring(split + 1);
            var name = head.text(fight, field + "/name");
            var last = met.getValue().getLast();
            String state = last.outcome() == null ? "fighting" : last.fate();
            return new Known(last.outcome() == null ? 0 : 1, new Entry(met.getKey(), name, state, last.clock()),
                    words(met.getKey(), name, head.text(fight, field + "/description"), last.fight().name()), null);
        }).toList();
    }

    /** The page of an opponent: the last {@value #MAX_PART} fights with them, how each ended, and what an assessment made known. */
    private Page adversary(Head head, Entry entry) {
        int split = entry.ref().lastIndexOf('/');
        var met = meetings(head).reversed().stream().filter(meeting -> meeting.adversary().equals(entry.ref())).limit(MAX_PART)
                .map(Met::meeting).toList();
        return page(head, Section.ADVERSARIES, entry, head.text(entry.ref().substring(0, split), "/participants/"
                + entry.ref().substring(split + 1) + "/description"), new Chronicle.Part(List.of(), null)).with(met);
    }

    /** One opponent in one fight. */
    private record Met(String adversary, Meeting meeting) { }

    /** Every opponent of every fight, the oldest fight first. */
    private List<Met> meetings(Head head) {
        var outcomes = new HashMap<String, String>();
        var known = new HashMap<List<String>, Insight>();
        jdbc.query("select event_type, payload::text from campaign_event where campaign_id = ? and visibility = 'PUBLIC' and "
                + "state_revision <= ? and event_type in ('ENCOUNTER_SETTLED', 'ASSESSMENT_RESOLVED') order by sequence", row -> {
                    JsonNode event = JSON.readTree(row.getString(2));
                    String encounter = event.path("encounterId").asString("");
                    if (row.getString(1).equals("ENCOUNTER_SETTLED")) {
                        outcomes.put(encounter, event.path("outcome").asString(null));
                    } else if (event.path("revealed").isObject()) {
                        var revealed = event.path("revealed");
                        // The newest one stands, as in the combat panel; Health left at that moment is no lasting knowledge.
                        known.put(List.of(encounter, event.path("targetId").asString("")), new Insight(revealed.path("healthMax").asInt(0),
                                revealed.path("guard").asInt(0), revealed.path("resistance").asInt(0), revealed.path("armor").asInt(0)));
                    }
                }, head.campaign(), head.revision());
        return jdbc.query("select p.participant_id, p.status, e.id::text, e.template_id, e.location_id, e.round, e.event_sequence, "
                + "s.world_time_seconds from encounter e join encounter_participant p on p.campaign_id = e.campaign_id and p.encounter_id = "
                + "e.id join campaign_event s on s.campaign_id = e.campaign_id and s.sequence = e.event_sequence where e.campaign_id = ? and "
                + "p.side = 'HOSTILE' and p.actor_id is null order by e.event_sequence, p.ordinal", (row, index) -> {
                    String encounter = row.getString(3);
                    String fight = row.getString(4);
                    return new Met(fight + "/" + row.getString(1), new Meeting(row.getLong(7), new Link(fight, head.text(fight, "/name")),
                            head.link(row.getString(5)), PlayPanels.Clock.at(row.getLong(8)), row.getInt(6), outcomes.get(encounter),
                            switch (row.getString(2)) {
                                case "DEFEATED" -> "defeated";
                                case "SURRENDERED" -> "surrendered";
                                case "ESCAPED" -> "escaped";
                                default -> "standing";
                            }, known.get(List.of(encounter, row.getString(1)))));
                }, head.campaign());
    }

    // The chronicle.

    /** Everything one command brought about: its sentences in order, and the story that was told of it. */
    private Optional<Page> turn(Head head, String ref) {
        long sequence;
        try {
            sequence = Long.parseLong(ref);
        } catch (NumberFormatException other) {
            return Optional.empty();
        }
        var found = jdbc.query("select operation_id from campaign_event where campaign_id = ? and sequence = ? and visibility = 'PUBLIC' "
                + "and state_revision <= ?", (row, index) -> row.getObject(1, UUID.class), head.campaign(), sequence, head.revision());
        if (found.isEmpty()) {
            return Optional.empty();
        }
        UUID operation = found.getFirst();
        var lines = new ArrayList<Chronicle.Line>();
        Long older = null;
        do {
            var part = chronicle.read(head.teller(), older, MAX_PART, new Chronicle.Only("e.operation_id = ?", List.of(operation)),
                    line -> true);
            lines.addAll(part.lines());
            older = part.nextBefore();
        } while (older != null && lines.size() < MAX_TURN);
        Collections.reverse(lines);
        var passages = new ArrayList<Passage>();
        jdbc.query("select passage_locale, passages::text from narration_publication where campaign_id = ? and operation_id = ?", row -> {
            for (JsonNode passage : JSON.readTree(row.getString(2))) {
                passages.add(new Passage(passage.path("speakerName").asString(null), passage.path("text").asString(), row.getString(1)));
            }
        }, head.campaign(), operation);
        var ends = jdbc.queryForObject("select min(sequence), max(sequence) from campaign_event where campaign_id = ? and operation_id = ? "
                + "and visibility = 'PUBLIC'", (row, index) -> new long[] {row.getLong(1), row.getLong(2)}, head.campaign(), operation);
        Long previous = neighbour(head, "max(sequence)", "sequence < ?", ends[0]);
        Long next = neighbour(head, "min(sequence)", "sequence > ?", ends[1]);
        var place = head.link(head.journey().at(ends[1]));
        var clock = jdbc.queryForObject("select world_time_seconds from campaign_event where campaign_id = ? and sequence = ?",
                (row, index) -> PlayPanels.Clock.at(row.getLong(1)), head.campaign(), ends[1]);
        return Optional.of(page(head, Section.CHRONICLE, new Entry(ref, place == null ? null : place.name(), "told", clock), null,
                new Chronicle.Part(lines, null)).with(new Turn(place, previous, next, older == null, List.copyOf(passages))));
    }

    /** The closest public event of another command on one side of this one, or null. */
    private Long neighbour(Head head, String closest, String side, long sequence) {
        return jdbc.queryForObject("select " + closest + " from campaign_event where campaign_id = ? and visibility = 'PUBLIC' and "
                + "state_revision <= ? and " + side, Long.class, head.campaign(), head.revision(), sequence);
    }

    private static List<Event> events(Head head, List<Chronicle.Line> lines) {
        return lines.stream().map(line -> new Event(line.sequence(), line.type(), line.revision(),
                PlayPanels.Clock.at(line.seconds()), head.link(head.journey().at(line.sequence())), line.statement())).toList();
    }

    private static Page page(Head head, Section section, Entry entry, PlayPanels.Text text, Chronicle.Part part) {
        return new Page(head.scope(), head.locale().tag(), head.content() != null, section.wire(), entry, text, null, null, null, List.of(),
                null, events(head, part.lines()), part.nextBefore());
    }

    /** What a place is called, for a search; an empty text for none. */
    private static String title(Head head, String place) {
        var name = place == null ? null : head.text(place, "/name");
        return name == null ? "" : name.text();
    }

    /** Everything of an entry a search can find: its texts, or its identity when it has no name, which is what the page shows then. */
    private static List<String> words(String ref, PlayPanels.Text name, PlayPanels.Text... texts) {
        return Stream.concat(Stream.of(name == null ? ref : name.text()),
                Arrays.stream(texts).filter(Objects::nonNull).map(PlayPanels.Text::text)).toList();
    }

    /** An entry with where it is listed, what a search finds it by, and the quest it is, if it is one. */
    private record Known(int rank, Entry entry, List<String> words, PlayPanels.Quest quest) {
        /** @return what it is listed under */
        String title() {
            return words.getFirst();
        }
    }

    /** The words of a search. */
    private record Search(List<String> words) {
        Search(String query) {
            this(query.isEmpty() ? List.of() : List.of(plain(query).split("\\s+")));
        }

        /** Whether some texts together hold every word. */
        boolean finds(List<String> texts) {
            if (words.isEmpty()) {
                return true;
            }
            String all = plain(String.join("\n", texts));
            return words.stream().allMatch(all::contains);
        }

        /** Without case and accents. */
        private static String plain(String text) {
            return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
        }
    }

    /** The authorized campaign as the snapshot sees it; the player's character is null in a campaign without one. */
    private record Head(PlayPanels.Scope scope, SupportedLocale locale, PanelContent content, UUID player, String hero, String here,
            Journey journey) {
        Head travelled(Journey journey) {
            return new Head(scope, locale, content, player, hero, here, journey);
        }

        UUID campaign() {
            return scope.campaignId();
        }

        long revision() {
            return scope.stateRevision();
        }

        Chronicle.Teller teller() {
            return new Chronicle.Teller(campaign(), player, hero, revision(), locale, content);
        }

        /** @return what the pack says of a location, or null */
        PanelContent.Place place(String id) {
            return content == null ? null : content.places().get(id);
        }

        /** @return a public text, or null */
        PlayPanels.Text text(String definition, String field) {
            return content == null ? null : content.text(locale, definition, field).orElse(null);
        }

        /** @return a definition with its name, or null for none */
        Link link(String definition) {
            return definition == null ? null : new Link(definition, text(definition, "/name"));
        }
    }

    /** A thing with a page or at least a name; without a public name the page shows the identity. */
    public record Link(String ref, PlayPanels.Text name) { }

    /**
     * One line of an index.
     *
     * @param ref names the page inside its section
     * @param name public name, or null when the pack has none
     * @param state places: {@code here}, {@code visited}, {@code reachable} or {@code heard}; things: {@code carried} or {@code past};
     *        quests: their status; adversaries: {@code fighting}, {@code standing}, {@code defeated}, {@code surrendered} or
     *        {@code escaped}, as the last fight left them; a turn of the chronicle: {@code told}
     * @param clock last arrival at a place, first public event of a thing, last fight with an adversary, or null
     */
    public record Entry(String ref, PlayPanels.Text name, String state, PlayPanels.Clock clock) { }

    /**
     * One event of the past.
     *
     * @param sequence names its turn in the chronicle
     * @param place where the character was, or null
     */
    public record Event(long sequence, String type, long stateRevision, PlayPanels.Clock clock, Link place, String statement) { }

    /**
     * One part of an index.
     *
     * @param scope identity and revision tokens
     * @param locale language of the sentences
     * @param contentAvailable false when the pinned content could not be loaded: nothing has a name then, and quests are missing
     * @param section which index
     * @param total entries found, or null for the chronicle, whose events are counted by nobody
     * @param entries entries of any section but the chronicle
     * @param events events of the chronicle, the newest first
     * @param next cursor of the next part, or null after the last; the chronicle can have one after a part with nothing found in it
     */
    public record Index(PlayPanels.Scope scope, String locale, boolean contentAvailable, String section, Integer total,
            List<Entry> entries, List<Event> events, Long next) { }

    /** A way between the place of the page and another one. */
    public record Way(Link place, long seconds) { }

    /**
     * What only the page of a place has.
     *
     * @param first when the character first came there, or null when they have not been there or it is not on record
     * @param last when they last came there, or null
     * @param visits how often they came, 0 for a place without a recorded visit
     * @param ways the ways out of a place they have been to, or the ways to one they have not
     */
    public record PlaceFacts(PlayPanels.Clock first, PlayPanels.Clock last, int visits, List<Way> ways) { }

    /** What only the page of a thing has: how many the character holds, how it looks and how rare it is. */
    public record ThingFacts(long held, PlayPanels.Text appearance, String rarity, PlayPanels.Text rarityName) { }

    /** What an assessment made known of an opponent. */
    public record Insight(int health, int guard, int resistance, int armor) { }

    /**
     * One fight with an opponent.
     *
     * @param sequence event that began it, which names its turn in the chronicle
     * @param fight the fight
     * @param place where it was
     * @param clock when it began
     * @param round last round
     * @param outcome how it ended, as the receipt names it, or null while it goes on
     * @param fate {@code standing}, {@code defeated}, {@code surrendered} or {@code escaped}
     * @param known what the character found out about the opponent, or null
     */
    public record Meeting(long sequence, Link fight, Link place, PlayPanels.Clock clock, int round, String outcome, String fate,
            Insight known) { }

    /** A published piece of the story, with whoever speaks in it, or null for the narrator. */
    public record Passage(String speaker, String text, String locale) { }

    /**
     * What only a turn of the chronicle has.
     *
     * @param place where the character was at its end
     * @param previous an event of the turn before, or null at the beginning
     * @param next an event of the turn after, or null at the end
     * @param complete whether all its sentences are there
     * @param passages the story published about it, possibly none
     */
    public record Turn(Link place, Long previous, Long next, boolean complete, List<Passage> passages) { }

    /**
     * One page. Of {@code place}, {@code thing}, {@code quest}, {@code meetings} and {@code turn} only what belongs to its section is
     * there.
     *
     * @param entry its line in the index
     * @param text what the pack tells of it, or null
     * @param meetings the last fights with an adversary, the newest first
     * @param events what happened with it, the newest first; in a turn the oldest first
     * @param nextBefore cursor of older events, or null
     */
    public record Page(PlayPanels.Scope scope, String locale, boolean contentAvailable, String section, Entry entry, PlayPanels.Text text,
            PlaceFacts place, ThingFacts thing, PlayPanels.Quest quest, List<Meeting> meetings, Turn turn, List<Event> events,
            Long nextBefore) {
        private Page with(PlaceFacts facts) {
            return new Page(scope, locale, contentAvailable, section, entry, text, facts, null, null, List.of(), null, events, nextBefore);
        }

        private Page with(ThingFacts facts) {
            return new Page(scope, locale, contentAvailable, section, entry, text, null, facts, null, List.of(), null, events, nextBefore);
        }

        private Page with(PlayPanels.Quest facts) {
            return new Page(scope, locale, contentAvailable, section, entry, text, null, null, facts, List.of(), null, events, nextBefore);
        }

        private Page with(List<Meeting> facts) {
            return new Page(scope, locale, contentAvailable, section, entry, text, null, null, null, List.copyOf(facts), null, events,
                    nextBefore);
        }

        private Page with(Turn facts) {
            return new Page(scope, locale, contentAvailable, section, entry, text, null, null, null, List.of(), facts, events, nextBefore);
        }
    }
}
