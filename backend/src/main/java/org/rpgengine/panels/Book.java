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
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.rpgengine.knowledge.KnowledgeLedger;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.narration.BondView;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestStatus;
import org.rpgengine.quests.Reputation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The in-game book of one campaign (P22.9, ADR 0087, ADR 0089, ADR 0090): an index and one page for each place, person, thing, recipe, quest,
 * statement, faction and adversary the player's character knows and each ending the story has reached, and the chronicle of what happened.
 *
 * <p><b>It fills itself.</b> Every page is read from rows that play has stored: visits and moves, people seen and what was between them and
 * the character, held and passed on items, quest states, what was learned and from whom, fights with their participants, public events and
 * the story published about them. No model writes it, nobody has to keep it, and a
 * campaign begun before the book existed has one too.
 *
 * <p><b>Known first, then anything else.</b> The entries the character knows are decided before the words of a search, the order, the
 * count and the cursor are applied to them. So nothing unknown leaves an empty line, changes a count or answers a search, and the page of
 * something unknown is as absent as the page of something that does not exist. What counts as known is said at each reader below.
 *
 * <p><b>Consistency.</b> Like {@link PlayPanels}, everything is read in one read-only repeatable-read snapshot after the owner, adventure
 * and campaign scope is authorized, texts come only from public pack text, and nothing is written, drawn or advanced.
 *
 * <p><b>What is new.</b> Every entry carries the revision in which what the character knows of it last grew; each reader below says what
 * counts. It is new while the player has not opened its page, or marked its section as read, since then ({@link BookMarks}). Coming back to
 * a place, meeting somebody again and using a thing add events to a page and do not make it new.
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
            "ITEM_SPENT", "ITEM_TAKEN", "ITEM_EQUIPPED", "ITEM_UNEQUIPPED", "COMBAT_ITEM_USED", "ITEM_READIED", "PROMISE_KEPT"};
    /** Whether the player's character, the next parameter, took part in such an event. */
    private static final String MINE = "? in (e.payload ->> 'actorId', e.payload ->> 'counterpartyActorId', "
            + "e.payload ->> 'recipientActorId', e.payload ->> 'fromActorId', e.payload ->> 'toActorId', e.payload ->> 'debtorActorId')";
    /** Whether an event names somebody, the next parameter, in any part. */
    private static final String MET = "(? in (e.payload ->> 'actorId', e.payload ->> 'speakerActorId', e.payload ->> 'recipientActorId', "
            + "e.payload ->> 'fromActorId', e.payload ->> 'toActorId', e.payload ->> 'counterpartyActorId', e.payload ->> "
            + "'informantActorId', e.payload ->> 'debtorActorId', e.payload ->> 'creditorActorId', e.payload ->> 'subjectActorId', "
            + "e.payload ->> 'personActorId', e.payload ->> 'byActorId'))";
    /** The endings the story has reached, for a campaign, a revision and the player's character. */
    private static final String ENDINGS = "campaign_id = ? and event_type = 'ENDING_REACHED' and visibility = 'PUBLIC' and "
            + "state_revision <= ? and payload ->> 'actorId' = ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate snapshot;
    private final PanelContents contents;
    private final PlayPanels panels;
    private final Chronicle chronicle;
    private final Milestones milestones;
    private final KnownPeople acquaintances;
    private final KnownTales learned;

    /** The parts of the book. */
    public enum Section {
        /** Places the character has been to, knows the way to or was told about. */
        PLACES,
        /** People the character has seen, dealt with or was told about. */
        PEOPLE,
        /** Things the character holds or has held. */
        THINGS,
        /** Abilities of the player's own making. */
        RECIPES,
        /** Quests the character has discovered. */
        QUESTS,
        /** Facts and rumors the character has learned. */
        TALES,
        /** Factions whose view of the character a quest has changed. */
        FACTIONS,
        /** Opponents the character has fought. */
        ADVERSARIES,
        /** Endings the story has reached (P22.11-C). */
        ENDINGS,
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
     * @param milestones reader of the turning points
     */
    Book(JdbcTemplate jdbc, PlatformTransactionManager manager, PanelContents contents, PlayPanels panels, Milestones milestones) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.contents = Objects.requireNonNull(contents, "contents");
        this.panels = Objects.requireNonNull(panels, "panels");
        this.milestones = Objects.requireNonNull(milestones, "milestones");
        chronicle = new Chronicle(jdbc);
        acquaintances = new KnownPeople(jdbc);
        learned = new KnownTales(jdbc);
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
        bounded(cursor, limit);
        var search = Search.of(query);
        return within(owner, adventure, campaign, head -> {
            if (section == Section.CHRONICLE) {
                return past(head, search, wanted -> chronicle.read(head.teller(), cursor, limit, Chronicle.Only.ALL, wanted));
            }
            var all = known(head, section);
            var known = all.stream().filter(entry -> search.finds(entry.words())).toList();
            int from = (int) Math.min(cursor == null ? 0 : cursor, known.size());
            int to = Math.min(from + limit, known.size());
            return new Index(head.scope(), head.locale().tag(), head.content() != null, section.wire(), known.size(),
                    (int) all.stream().filter(entry -> entry.entry().fresh()).count(), null,
                    known.subList(from, to).stream().map(Known::entry).toList(), List.of(), to < known.size() ? (long) to : null);
        });
    }

    /**
     * Read one part of the chronicle with the turning points of the story alone (P22.13-A, {@link Milestones}).
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param query words every listed event must contain, as in {@link #index}
     * @param cursor {@link Index#next} of the part before, or null for the first
     * @param limit most events, 1 to {@value #MAX_PART}
     * @return the part, in the form of the chronicle's index
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalArgumentException for an invalid query, cursor or limit
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Index turningPoints(UUID owner, UUID adventure, UUID campaign, String query, Long cursor, int limit) {
        bounded(cursor, limit);
        var search = Search.of(query);
        return within(owner, adventure, campaign, head -> past(head, search, wanted -> milestones.part(head.teller(), cursor, limit,
                wanted)));
    }

    /** Some of the past as an index: events whose sentence, or the place where they happened, holds the words of a search. */
    private static Index past(Head head, Search search, Function<Predicate<Chronicle.Line>, Chronicle.Part> read) {
        var part = read.apply(line -> search.finds(List.of(line.statement(), title(head, head.journey().at(line.sequence())))));
        return new Index(head.scope(), head.locale().tag(), head.content() != null, Section.CHRONICLE.wire(), null, null,
                head.kept().seen(Section.CHRONICLE, ""), List.of(), events(head, part.lines()), part.nextBefore());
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
                case PEOPLE -> person(head, entry.entry(), before, limit);
                case THINGS -> thing(head, entry.entry(), before, limit);
                case RECIPES -> recipe(head, entry.entry(), before, limit);
                case QUESTS -> quest(head, entry, before, limit);
                case TALES -> tale(head, entry.entry(), before, limit);
                case FACTIONS -> faction(head, entry.entry());
                case ADVERSARIES -> adversary(head, entry.entry());
                case ENDINGS -> ending(head, entry.entry(), before, limit);
                case CHRONICLE -> throw new IllegalStateException("the chronicle has turns");
            });
        });
    }

    /**
     * Say which revision a reader of a page has before them.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param section which part of the book
     * @param ref {@link Entry#ref} of an entry, or null for the whole section; the chronicle has no entries
     * @return the current revision, or empty when the character does not know of such a thing
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    OptionalLong revision(UUID owner, UUID adventure, UUID campaign, Section section, String ref) {
        Objects.requireNonNull(section, "section");
        return within(owner, adventure, campaign, head -> ref == null || known(head, section).stream()
                .anyMatch(entry -> entry.entry().ref().equals(ref)) ? OptionalLong.of(head.revision()) : OptionalLong.empty());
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
                            row.getObject(4, UUID.class), row.getString(5), row.getString(6), null, null), campaign, adventure, owner);
            if (heads.isEmpty()) {
                throw new PlayPanels.ScopeUnavailable();
            }
            return read.apply(heads.getFirst().with(journey(heads.getFirst()), BookMarks.read(jdbc, campaign)));
        }));
    }

    private static void bounded(Long cursor, int limit) {
        if (limit < 1 || limit > MAX_PART || cursor != null && cursor < 1) {
            throw new IllegalArgumentException("invalid part of the book");
        }
    }

    /** What the character knows of a section, bookmarks first and then in the order of the section; without a character nothing. */
    private List<Known> known(Head head, Section section) {
        if (head.player() == null) {
            return List.of();
        }
        var entries = switch (section) {
            case PLACES -> places(head);
            case PEOPLE -> people(head);
            case THINGS -> things(head);
            case RECIPES -> recipes(head);
            case QUESTS -> quests(head);
            case TALES -> tales(head);
            case FACTIONS -> factions(head);
            case ADVERSARIES -> adversaries(head);
            case ENDINGS -> endings(head);
            case CHRONICLE -> throw new IllegalStateException("the chronicle has no entries");
        };
        var alphabet = Collator.getInstance(Locale.forLanguageTag(head.locale().tag()));
        return entries.stream().sorted(Comparator.comparing((Known entry) -> !entry.entry().pinned()).thenComparingInt(Known::rank)
                .thenComparing(Known::title, alphabet).thenComparing(entry -> entry.entry().ref())).toList();
    }

    // Places.

    /**
     * The places the character knows: those they have been to, those an open way leads to from there, those they were told exist, and
     * those somebody told them something about. A place the pack keeps secret is known only once the character has been there or its
     * existence was revealed to them; a rumor about it, or a secret way to it, is not enough. What they know grows with the first arrival
     * and with every statement about it.
     */
    private List<Known> places(Head head) {
        var journey = head.journey();
        var known = new LinkedHashMap<String, PlaceState>();
        for (String place : journey.visited()) {
            known.put(place, place.equals(head.here()) ? PlaceState.HERE : PlaceState.VISITED);
        }
        var revealed = revealed(head).stream().filter(ref -> ref.startsWith("location:")).map(ref -> ref.substring("location:".length()))
                .collect(Collectors.toSet());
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
        var news = new HashMap<String, Long>();
        learned.all(head.campaign(), head.player()).forEach(tale -> news.merge(tale.subject(), tale.revision(), Math::max));
        return known.entrySet().stream().map(place -> {
            var name = head.text(place.getKey(), "/name");
            var visit = journey.visit(place.getKey());
            return new Known(place.getValue().ordinal(), head.entry(Section.PLACES, place.getKey(), name, place.getValue().wire(),
                    visit == null ? null : PlayPanels.Clock.at(visit.last()), Math.max(journey.since(place.getKey()),
                            news.getOrDefault(KnowledgeRefs.location(place.getKey()), 0L))),
                    words(place.getKey(), name, head.text(place.getKey(), "/description")), null);
        }).toList();
    }

    /** Typed references of everything that was revealed to the character. */
    private Set<String> revealed(Head head) {
        return KnowledgeLedger.revealed(jdbc, head.campaign(), head.player());
    }

    /** The page of a place: when the character was there, the ways, people and statements they know of it, and what happened there. */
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
                        visit == null ? null : PlayPanels.Clock.at(visit.last()), visit == null ? 0 : visit.times(), List.copyOf(ways),
                        acquainted(head).stream().filter(person -> person.sighting() != null && entry.ref().equals(person.sighting().place()))
                                .sorted(Comparator.comparing(KnownPeople.Person::tie).thenComparing(person -> -person.sighting().seconds()))
                                .limit(MAX_PART).map(person -> entry(head, person)).toList(),
                        about(head, KnowledgeRefs.location(entry.ref()))));
    }

    /** Where the player's character has been, from their own moves, the recorded visits and where they are now. */
    private Journey journey(Head head) {
        if (head.player() == null) {
            return new Journey(null, List.of(), List.of());
        }
        var moves = jdbc.query("select sequence, world_time_seconds, payload ->> 'from', payload ->> 'to', state_revision from "
                + "campaign_event where campaign_id = ? and event_type = 'ACTOR_MOVED' and visibility = 'PUBLIC' and state_revision <= ? "
                + "and payload ->> 'actorId' = ? order by sequence", (row, index) -> new Move(row.getLong(1), row.getLong(2), row.getString(3),
                        row.getString(4), row.getLong(5)), head.campaign(), head.revision(), head.player().toString());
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
    private record Move(long sequence, long seconds, String from, String to, long revision) { }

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

        /** @return the revision of the first arrival in a place, or 0 for one the character began in or never came to */
        long since(String place) {
            return place.equals(start) ? 0 : moves.stream().filter(move -> move.to().equals(place)).mapToLong(Move::revision).findFirst()
                    .orElse(0);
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

    // People.

    /** Everybody the character knows, as {@link KnownPeople} decides it; without the pack's content only those they saw or had revealed. */
    private List<KnownPeople.Person> acquainted(Head head) {
        return acquaintances.all(head.campaign(), head.player(), head.here(), head.content() == null ? Set.of() : head.content().disclosed(),
                revealed(head));
    }

    /** The people the character knows: who is here, who was seen, and who was only spoken of. Looks and role are known by sight. */
    private List<Known> people(Head head) {
        return acquainted(head).stream().map(person -> {
            var entry = entry(head, person);
            return new Known(person.tie().ordinal(), entry, person.seen() ? words(entry.ref(), entry.name(),
                    head.text(person.definition(), "/role"), head.text(person.definition(), "/description"))
                    : words(entry.ref(), entry.name()), null);
        }).toList();
    }

    private static Entry entry(Head head, KnownPeople.Person person) {
        return head.entry(Section.PEOPLE, person.id().toString(), head.said(person.name(), head.locale().tag()),
                person.tie().name().toLowerCase(Locale.ROOT), person.sighting() == null ? null
                        : PlayPanels.Clock.at(person.sighting().seconds()), person.changed());
    }

    /**
     * The page of a person: how the two met, where the character last knew them to be, what became of them as far as the character knows,
     * the bond, what they promised each other, what the character knows about them and has from them, and what happened with them.
     */
    private Page person(Head head, Entry entry, Long before, int limit) {
        var people = acquainted(head);
        var person = people.stream().filter(one -> one.id().toString().equals(entry.ref())).findFirst().orElseThrow();
        var met = person.met();
        var sighting = person.sighting();
        var life = acquaintances.life(head.campaign(), head.player(), person);
        var bond = head.content() == null ? null : BondView.about(jdbc, head.campaign(), head.player(), head.content().bonds(), person.id())
                .map(known -> PlayPanels.bond(known, person.name(), head.content(), head.locale())).orElse(null);
        var facts = new PersonFacts(person.seen() ? head.text(person.definition(), "/role") : null,
                met == null ? null : new First(met.sequence(), head.link(met.place()), PlayPanels.Clock.at(met.seconds())),
                sighting == null ? null : new Last(head.link(sighting.place()), PlayPanels.Clock.at(sighting.seconds()), sighting.observed(),
                        link(head, people, sighting.informant()), sighting.missed() == null ? null
                                : PlayPanels.Clock.at(sighting.missed())),
                life == null ? null : life.token(), bond,
                acquaintances.stages(head.campaign(), head.player(), person.id()).stream().map(stage -> new Stage(stage.sequence(),
                        head.said(stage.name(), stage.locale()), PlayPanels.Clock.at(stage.seconds()))).toList(),
                acquaintances.vows(head.campaign(), head.player(), person.id()).stream().map(vow -> new Vow(vow.kind(), vow.owed(),
                        head.said(vow.terms(), vow.locale()), vow.status().toLowerCase(Locale.ROOT), PlayPanels.Clock.at(vow.made()),
                        vow.due() == null ? null : PlayPanels.Clock.at(vow.due()), vow.ended() == null ? null
                                : PlayPanels.Clock.at(vow.ended()))).toList(),
                about(head, KnowledgeRefs.actor(person.id())),
                learned.all(head.campaign(), head.player()).stream().filter(tale -> person.id().equals(tale.informant())).limit(MAX_PART)
                        .map(tale -> entry(head, tale)).toList());
        String id = person.id().toString();
        String self = head.player().toString();
        // What the two did with each other, and what the character saw this person be part of or stand by.
        var part = chronicle.read(head.teller(), before, limit, new Chronicle.Only("(" + MET + " and " + MET + " or exists(select 1 from "
                + "actor_episode p where p.campaign_id = e.campaign_id and p.event_sequence = e.sequence and p.actor_id = ? and "
                + "p.noticed))", List.of(self, id, person.id())), line -> true);
        return page(head, Section.PEOPLE, entry, person.seen() ? head.text(person.definition(), "/description") : null, part).with(facts);
    }

    /** A person with the page they have in the book, or null for nobody and for somebody the character does not know. */
    private static Link link(Head head, List<KnownPeople.Person> people, UUID person) {
        return people.stream().filter(known -> known.id().equals(person)).findFirst().map(known -> new Link(known.id().toString(),
                head.said(known.name(), head.locale().tag()))).orElse(null);
    }

    // Things.

    /**
     * The kinds of item the character holds, and those a public event shows they gave, received, used, wore, traded or were refused. What
     * they know grows whenever some are made for them or change hands, also to pay a debt.
     */
    private List<Known> things(Head head) {
        var held = held(head);
        var seen = new LinkedHashMap<String, Long>();
        var moved = new HashMap<String, Long>();
        jdbc.query("select i.item, min(e.world_time_seconds), coalesce(max(e.state_revision) filter (where e.event_type in "
                + "('ITEM_CREATED', 'ITEM_TRANSFERRED', 'ITEM_TRADED', 'PROMISE_KEPT')), 0) from campaign_event e cross join "
                + "lateral (select e.payload ->> 'definitionId' as item union all select line ->> 'definitionId' from "
                + "jsonb_array_elements(coalesce(e.payload -> 'offered', '[]'::jsonb) || coalesce(e.payload -> 'requested', "
                + "'[]'::jsonb)) line) i where e.campaign_id = ? and e.visibility = 'PUBLIC' and e.state_revision <= ? "
                + "and e.event_type = any(cast(? as text[])) and " + MINE + " and i.item is not null "
                + "group by i.item order by i.item", row -> {
                    seen.put(row.getString(1), row.getLong(2));
                    moved.put(row.getString(1), row.getLong(3));
                }, head.campaign(), head.revision(), ITEM_EVENTS, head.player().toString());
        held.keySet().forEach(item -> seen.putIfAbsent(item, null));
        return seen.entrySet().stream().map(item -> {
            boolean carried = held.containsKey(item.getKey());
            var name = head.text(item.getKey(), "/name");
            return new Known(carried ? 0 : 1, head.entry(Section.THINGS, item.getKey(), name, carried ? "carried" : "past",
                    item.getValue() == null ? null : PlayPanels.Clock.at(item.getValue()), moved.getOrDefault(item.getKey(), 0L)),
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

    // Recipes.

    /** The abilities the player made, each in its latest version, under the name the player gave it; a new version is news. */
    private List<Known> recipes(Head head) {
        return jdbc.query("select distinct on (recipe_id) recipe_id, label, learned_world_time, learned_revision from learned_recipe "
                + "where campaign_id = ? and actor_id = ? order by recipe_id, version desc", (row, index) -> {
                    var name = head.said(row.getString(2), head.locale().tag());
                    return new Known(0, head.entry(Section.RECIPES, row.getString(1), name, "learned", PlayPanels.Clock.at(row.getLong(3)),
                            row.getLong(4)), words(row.getString(1), name), null);
                }, head.campaign(), head.player());
    }

    /** The page of a recipe: what its latest version costs, and when each version was learned. */
    private Page recipe(Head head, Entry entry, Long before, int limit) {
        var facts = jdbc.queryForObject("select version, action_points, focus, cooldown_rounds from learned_recipe where campaign_id = ? "
                + "and actor_id = ? and recipe_id = ? order by version desc limit 1", (row, index) -> new RecipeFacts(row.getInt(1),
                        row.getInt(2), row.getInt(3), row.getInt(4)), head.campaign(), head.player(), entry.ref());
        var part = chronicle.read(head.teller(), before, limit, new Chronicle.Only("e.event_type = 'RECIPE_LEARNED' and e.payload ->> "
                + "'actorId' = ? and e.payload ->> 'recipeId' = ?", List.of(head.player().toString(), entry.ref())), line -> true);
        return page(head, Section.RECIPES, entry, null, part).with(facts);
    }

    // Endings.

    /**
     * The endings the story has reached, the newest first, in the words they were told in. That there are others is not said, here or
     * anywhere else.
     */
    private List<Known> endings(Head head) {
        return jdbc.query("select payload ->> 'momentId', payload ->> 'name', payload ->> 'locale', payload ->> 'statement', "
                + "payload ->> 'statementLocale', world_time_seconds, state_revision from campaign_event where " + ENDINGS
                + " order by sequence desc", (row, index) -> {
                    var name = head.said(row.getString(2), row.getString(3));
                    return new Known(index, head.entry(Section.ENDINGS, row.getString(1), name, "reached",
                            PlayPanels.Clock.at(row.getLong(6)), row.getLong(7)), words(row.getString(1), name,
                                    head.said(row.getString(4), row.getString(5))), null);
                }, head.campaign(), head.revision(), head.player().toString());
    }

    /** The page of an ending: its epilogue, and how it began. */
    private Page ending(Head head, Entry entry, Long before, int limit) {
        var epilogue = jdbc.query("select payload ->> 'statement', payload ->> 'statementLocale' from campaign_event where " + ENDINGS
                + " and payload ->> 'momentId' = ? order by sequence", (row, index) -> head.said(row.getString(1), row.getString(2)),
                head.campaign(), head.revision(), head.player().toString(), entry.ref()).getFirst();
        var part = chronicle.read(head.teller(), before, limit, new Chronicle.Only("e.event_type = 'MOMENT_BEGAN' and e.payload ->> "
                + "'actorId' = ? and e.payload ->> 'momentId' = ?", List.of(head.player().toString(), entry.ref())), line -> true);
        return page(head, Section.ENDINGS, entry, epilogue, part);
    }

    // Quests.

    /**
     * The quests the panels list, by the same rule: discovered ones, and a hidden one only after it has ended. A quest is news when its
     * status changes and when something it asks for is done.
     */
    private List<Known> quests(Head head) {
        var order = List.of(QuestStatus.ACTIVE.wire(), QuestStatus.AVAILABLE.wire(), QuestStatus.SUSPENDED.wire(),
                QuestStatus.COMPLETED.wire(), QuestStatus.FAILED.wire());
        var moved = new HashMap<String, Long>();
        jdbc.query("select s.quest_id, greatest(s.updated_revision, max(o.satisfied_revision)) from quest_state s left join quest_objective o "
                + "on o.campaign_id = s.campaign_id and o.quest_id = s.quest_id where s.campaign_id = ? group by s.campaign_id, s.quest_id",
                row -> {
                    moved.put(row.getString(1), row.getLong(2));
                }, head.campaign());
        return panels.quests(head.campaign(), head.player(), head.content(), head.locale(), head.revision()).stream().map(quest -> {
            var texts = new ArrayList<PlayPanels.Text>();
            texts.add(quest.summary());
            quest.objectives().forEach(objective -> {
                texts.add(objective.description());
                texts.add(objective.answer());
            });
            if (quest.outcome() != null) {
                texts.add(quest.outcome().description());
            }
            return new Known(order.indexOf(quest.status()), head.entry(Section.QUESTS, quest.id(), quest.name(), quest.status(), null,
                    moved.getOrDefault(quest.id(), 0L)), words(quest.id(), quest.name(), texts.toArray(PlayPanels.Text[]::new)), quest);
        }).toList();
    }

    /** The page of a quest: what the panels say of it, and its public events. */
    private Page quest(Head head, Known known, Long before, int limit) {
        var part = chronicle.read(head.teller(), before, limit, new Chronicle.Only("e.payload ->> 'questId' = ?",
                List.of(known.entry().ref())), line -> true);
        return page(head, Section.QUESTS, known.entry(), known.quest().summary(), part).with(known.quest());
    }

    // Facts and rumors.

    /** What the character has learned in words, the last first; a statement is listed and found by what it says, and news when learned. */
    private List<Known> tales(Head head) {
        var known = new ArrayList<Known>();
        for (var tale : learned.all(head.campaign(), head.player())) {
            var entry = entry(head, tale);
            known.add(new Known(known.size(), entry, words(entry.ref(), entry.name()), null));
        }
        return known;
    }

    private static Entry entry(Head head, KnownTales.Tale tale) {
        return head.entry(Section.TALES, tale.id().toString(), head.said(tale.statement(), tale.locale()),
                tale.stance().toLowerCase(Locale.ROOT), tale.seconds() == null ? null : PlayPanels.Clock.at(tale.seconds()), tale.revision());
    }

    /** What the character has learned about something, the last first and at most {@value #MAX_PART}. */
    private List<Entry> about(Head head, String subject) {
        return learned.all(head.campaign(), head.player()).stream().filter(tale -> tale.subject().equals(subject)).limit(MAX_PART)
                .map(tale -> entry(head, tale)).toList();
    }

    /** The page of a statement: how and from whom the character has it, what it is about, and each time they learned of it. */
    private Page tale(Head head, Entry entry, Long before, int limit) {
        var tale = learned.all(head.campaign(), head.player()).stream().filter(one -> one.id().toString().equals(entry.ref())).findFirst()
                .orElseThrow();
        var part = chronicle.read(head.teller(), before, limit, new Chronicle.Only("e.sequence in (select b.learned_event_sequence from "
                + "knowledge_belief b where b.campaign_id = e.campaign_id and b.holder_actor_id = ? and b.claim_id = ?)",
                List.of(head.player(), tale.id())), line -> true);
        return page(head, Section.TALES, entry, null, part).with(new TaleFacts(tale.acquisition() == null ? null
                : tale.acquisition().toLowerCase(Locale.ROOT), link(head, acquainted(head), tale.informant()), subject(head, tale.subject())));
    }

    /** The page of what a statement is about, or null when the character knows of no such thing: a rumor may name something hidden. */
    private Subject subject(Head head, String reference) {
        int split = reference.indexOf(':');
        String ref = reference.substring(split + 1);
        var sections = switch (reference.substring(0, split)) {
            case "actor" -> List.of(Section.PEOPLE);
            case "location" -> List.of(Section.PLACES);
            case "definition" -> List.of(Section.QUESTS, Section.THINGS, Section.FACTIONS);
            default -> List.<Section>of();
        };
        for (Section section : sections) {
            var found = known(head, section).stream().map(Known::entry).filter(entry -> entry.ref().equals(ref)).findFirst();
            if (found.isPresent()) {
                return new Subject(section.wire(), ref, found.get().name());
            }
        }
        return null;
    }

    // Factions.

    /**
     * The factions whose view of the character has changed: an ended quest the player can read moved it. A faction the pack keeps secret
     * is known only once its existence was revealed. How they stand is told in words, because the number is the author's instrument. Every
     * such quest is news.
     */
    private List<Known> factions(Head head) {
        if (head.content() == null) {
            return List.of();
        }
        var shifts = shifts(head);
        var standings = Reputation.of(head.content().quests(), shifts.stream().collect(Collectors.toMap(shift -> shift.quest().id(),
                shift -> shift.quest().outcome().id(), (one, same) -> one)));
        var revealed = revealed(head);
        var latest = new LinkedHashMap<String, Shift>();
        shifts.forEach(shift -> latest.putIfAbsent(shift.faction(), shift));
        return latest.entrySet().stream().filter(faction -> head.content().disclosed().contains(faction.getKey())
                || revealed.contains("definition:" + faction.getKey())).map(faction -> {
                    var name = head.text(faction.getKey(), "/name");
                    return new Known(0, head.entry(Section.FACTIONS, faction.getKey(), name, standing(standings.toward(faction.getKey())),
                            PlayPanels.Clock.at(faction.getValue().seconds()), faction.getValue().revision()), words(faction.getKey(), name,
                                    head.text(faction.getKey(), "/description")), null);
                }).toList();
    }

    /** How a faction sees the character, in a word. */
    static String standing(int value) {
        return value <= -50 ? "hostile" : value <= -10 ? "wary" : value < 10 ? "neutral" : value < 50 ? "friendly" : "trusted";
    }

    /** One quest that changed how a faction sees the character, and when it ended. */
    private record Shift(String faction, int delta, PlayPanels.Quest quest, long seconds, long revision) { }

    /** Every change by a quest the player can read, the latest first. */
    private List<Shift> shifts(Head head) {
        var ended = new HashMap<String, long[]>();
        jdbc.query("select s.quest_id, e.world_time_seconds, e.state_revision from quest_state s join campaign_event e on e.campaign_id "
                + "= s.campaign_id and e.sequence = s.event_sequence where s.campaign_id = ? and s.outcome_id is not null", row -> {
                    ended.put(row.getString(1), new long[] {row.getLong(2), row.getLong(3)});
                }, head.campaign());
        var shifts = new ArrayList<Shift>();
        for (var quest : panels.quests(head.campaign(), head.player(), head.content(), head.locale(), head.revision())) {
            var outcome = quest.outcome() == null ? null : head.content().quests().quests().get(quest.id())
                    .outcome(quest.outcome().id()).orElse(null);
            if (outcome != null) {
                long[] end = ended.getOrDefault(quest.id(), new long[2]);
                outcome.reputation().forEach(change -> shifts.add(new Shift(change.faction(), change.delta(), quest, end[0], end[1])));
            }
        }
        shifts.sort(Comparator.comparingLong(Shift::revision).reversed().thenComparing(shift -> shift.quest().id()));
        return shifts;
    }

    /** The page of a faction: what the pack tells of it, and which quests changed its view for better or worse. */
    private Page faction(Head head, Entry entry) {
        return page(head, Section.FACTIONS, entry, head.text(entry.ref(), "/description"), new Chronicle.Part(List.of(), null)).with(
                new FactionFacts(shifts(head).stream().filter(shift -> shift.faction().equals(entry.ref())).limit(MAX_PART)
                        .map(shift -> new Change(new Link(shift.quest().id(), shift.quest().name()), shift.delta() > 0 ? "better" : "worse",
                                PlayPanels.Clock.at(shift.seconds()))).toList()));
    }

    // Adversaries.

    /**
     * The hostile participants of the fights the character was in; entering a fight shows them all. The beginning and the end of a fight
     * are news, and so is what an assessment finds out.
     */
    private List<Known> adversaries(Head head) {
        var meetings = new LinkedHashMap<String, List<Met>>();
        meetings(head).forEach(met -> meetings.computeIfAbsent(met.adversary(), ref -> new ArrayList<>()).add(met));
        return meetings.entrySet().stream().map(met -> {
            int split = met.getKey().lastIndexOf('/');
            String fight = met.getKey().substring(0, split);
            String field = "/participants/" + met.getKey().substring(split + 1);
            var name = head.text(fight, field + "/name");
            var last = met.getValue().getLast().meeting();
            String state = last.outcome() == null ? "fighting" : last.fate();
            return new Known(last.outcome() == null ? 0 : 1, head.entry(Section.ADVERSARIES, met.getKey(), name, state, last.clock(),
                    met.getValue().stream().mapToLong(Met::revision).max().orElse(0)),
                    words(met.getKey(), name, head.text(fight, field + "/description"), last.fight().name()), null);
        }).toList();
    }

    /** The page of an opponent: the last {@value #MAX_PART} fights with them, how each ended, and what an assessment made known. */
    private Page adversary(Head head, Entry entry) {
        int split = entry.ref().lastIndexOf('/');
        var met = meetings(head).reversed().stream().filter(meeting -> meeting.adversary().equals(entry.ref())).limit(MAX_PART)
                .map(Met::meeting).toList();
        return page(head, Section.ADVERSARIES, entry, head.text(entry.ref().substring(0, split), "/participants/"
                + entry.ref().substring(split + 1) + "/description"), new Chronicle.Part(List.of(), null)).with(new Fights(met));
    }

    /** One opponent in one fight, with the revision in which the character last learned something of it. */
    private record Met(String adversary, Meeting meeting, long revision) { }

    /** Every opponent of every fight, the oldest fight first. */
    private List<Met> meetings(Head head) {
        var outcomes = new HashMap<String, String>();
        var known = new HashMap<List<String>, Insight>();
        // By fight for its end, and by fight and opponent for what was found out.
        var news = new HashMap<List<String>, Long>();
        jdbc.query("select event_type, payload::text, state_revision from campaign_event where campaign_id = ? and visibility = 'PUBLIC' and "
                + "state_revision <= ? and event_type in ('ENCOUNTER_SETTLED', 'ASSESSMENT_RESOLVED') order by sequence", row -> {
                    JsonNode event = JSON.readTree(row.getString(2));
                    String encounter = event.path("encounterId").asString("");
                    if (row.getString(1).equals("ENCOUNTER_SETTLED")) {
                        outcomes.put(encounter, event.path("outcome").asString(null));
                        news.put(List.of(encounter), row.getLong(3));
                    } else if (event.path("revealed").isObject()) {
                        var revealed = event.path("revealed");
                        // The newest one stands, as in the combat panel; Health left at that moment is no lasting knowledge.
                        known.put(List.of(encounter, event.path("targetId").asString("")), new Insight(revealed.path("healthMax").asInt(0),
                                revealed.path("guard").asInt(0), revealed.path("resistance").asInt(0), revealed.path("armor").asInt(0)));
                        news.put(List.of(encounter, event.path("targetId").asString("")), row.getLong(3));
                    }
                }, head.campaign(), head.revision());
        return jdbc.query("select p.participant_id, p.status, e.id::text, e.template_id, e.location_id, e.round, e.event_sequence, "
                + "s.world_time_seconds, s.state_revision from encounter e join encounter_participant p on p.campaign_id = e.campaign_id and "
                + "p.encounter_id = e.id join campaign_event s on s.campaign_id = e.campaign_id and s.sequence = e.event_sequence where e.campaign_id = ? and "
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
                            }, known.get(List.of(encounter, row.getString(1)))), Math.max(row.getLong(9), Math.max(
                                    news.getOrDefault(List.of(encounter), 0L), news.getOrDefault(List.of(encounter, row.getString(1)), 0L))));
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
        return Optional.of(page(head, Section.CHRONICLE, new Entry(ref, place == null ? null : place.name(), "told", clock, false,
                false), null,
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
        return new Page(head.scope(), head.locale().tag(), head.content() != null, section.wire(), entry, text, null, null, null, null, null,
                null, null, List.of(), null, events(head, part.lines()), part.nextBefore(), section == Section.CHRONICLE ? null
                        : head.kept().seen(section, entry.ref()), section == Section.CHRONICLE ? null
                                : head.kept().leaf(section, entry.ref()).mark());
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

        /** @throws IllegalArgumentException for more than {@value Book#MAX_QUERY} characters */
        static Search of(String query) {
            String asked = query == null ? "" : query.strip();
            if (asked.length() > MAX_QUERY) {
                throw new IllegalArgumentException("the search is too long");
            }
            return new Search(asked);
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
            Journey journey, BookMarks.Kept kept) {
        /** This campaign with where the character has been and what the player keeps. */
        Head with(Journey journey, BookMarks.Kept kept) {
            return new Head(scope, locale, content, player, hero, here, journey, kept);
        }

        /**
         * One line of an index, as the player left it.
         *
         * @param changed revision in which what the character knows of it last grew, or 0 for the beginning of the campaign
         */
        Entry entry(Section section, String ref, PlayPanels.Text name, String state, PlayPanels.Clock clock, long changed) {
            Long seen = kept.seen(section, ref);
            return new Entry(ref, name, state, clock, seen == null || changed > seen, kept.leaf(section, ref).mark().pinned());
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

        /** @return words that play has stored, with the language they are in */
        PlayPanels.Text said(String words, String language) {
            return new PlayPanels.Text(words, language, !language.equals(locale.tag()));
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
     * @param state places: {@code here}, {@code visited}, {@code reachable} or {@code heard}; people: {@code here}, {@code seen} or
     *        {@code heard}; things: {@code carried} or {@code past}; recipes: {@code learned}; quests: their status; facts and rumors:
     *        {@code knows}, {@code believes}, {@code rumored}, {@code suspects}, {@code doubts} or {@code common}; factions:
     *        {@code hostile}, {@code wary}, {@code neutral}, {@code friendly} or {@code trusted}; adversaries: {@code fighting},
     *        {@code standing}, {@code defeated}, {@code surrendered} or {@code escaped}, as the last fight left them; endings:
     *        {@code reached}; a turn of the chronicle: {@code told}
     * @param clock last arrival at a place, last time the character knew where a person was, first public event of a thing, when a recipe
     *        or a statement was learned, last change of a faction's view, last fight with an adversary, when an ending came, or null
     * @param fresh whether the character has learned of it, or something new of it, since the player last read its page or marked its
     *        section as read; false for a turn of the chronicle
     * @param pinned whether the player put a bookmark on its page
     */
    public record Entry(String ref, PlayPanels.Text name, String state, PlayPanels.Clock clock, boolean fresh, boolean pinned) { }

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
     * @param fresh how many entries of the whole section are new, whatever was searched for; null for the chronicle
     * @param seen revision up to which the player has read the chronicle, so that a later event is new; null when they never opened it, and
     *        for every other section
     * @param entries entries of any section but the chronicle
     * @param events events of the chronicle, the newest first
     * @param next cursor of the next part, or null after the last; the chronicle can have one after a part with nothing found in it
     */
    public record Index(PlayPanels.Scope scope, String locale, boolean contentAvailable, String section, Integer total, Integer fresh,
            Long seen, List<Entry> entries, List<Event> events, Long next) { }

    /** A way between the place of the page and another one. */
    public record Way(Link place, long seconds) { }

    /**
     * What only the page of a place has.
     *
     * @param first when the character first came there, or null when they have not been there or it is not on record
     * @param last when they last came there, or null
     * @param visits how often they came, 0 for a place without a recorded visit
     * @param ways the ways out of a place they have been to, or the ways to one they have not
     * @param people whom the character last knew to be there
     * @param tales what the character has learned about it, the last first
     */
    public record PlaceFacts(PlayPanels.Clock first, PlayPanels.Clock last, int visits, List<Way> ways, List<Entry> people,
            List<Entry> tales) { }

    /** The first thing the character and somebody were part of; {@code sequence} names its turn in the chronicle. */
    public record First(long sequence, Link place, PlayPanels.Clock clock) { }

    /**
     * Where the character last knew somebody to be.
     *
     * @param seen whether they saw them there themselves
     * @param informant who told them otherwise, or null
     * @param missed when they looked there again and did not find them, or null
     */
    public record Last(Link place, PlayPanels.Clock clock, boolean seen, Link informant, PlayPanels.Clock missed) { }

    /** A stage a bond has reached; {@code sequence} names its turn in the chronicle. */
    public record Stage(long sequence, PlayPanels.Text name, PlayPanels.Clock clock) { }

    /**
     * Something promised between the character and somebody.
     *
     * @param kind {@code PROMISE}, {@code OBLIGATION} or {@code AGREEMENT}
     * @param owed whether the character owes it
     * @param status {@code open}, {@code fulfilled}, {@code broken} or {@code released}
     * @param due when it is due, or null
     * @param ended when it ended, or null while it is open
     */
    public record Vow(String kind, boolean owed, PlayPanels.Text terms, String status, PlayPanels.Clock made, PlayPanels.Clock due,
            PlayPanels.Clock ended) { }

    /**
     * What only the page of a person has.
     *
     * @param role what they do, for somebody the character has seen, or null
     * @param first how the two met, or null when it is not on record
     * @param last where the character last knew them to be, or null
     * @param life {@code active}, {@code away}, {@code captive} or {@code dead} as far as the character knows, or null when they know
     *        nothing of it
     * @param bond how the two stand, as the panels tell it, or null when there is nothing to tell
     * @param stages what the bond has become, the first stage first
     * @param vows what they promised each other, the latest first
     * @param facts what the character has learned about them, the last first
     * @param told what the character has learned from them, the last first
     */
    public record PersonFacts(PlayPanels.Text role, First first, Last last, String life, PlayPanels.Bond bond, List<Stage> stages,
            List<Vow> vows, List<Entry> facts, List<Entry> told) { }

    /** What only the page of a recipe has: its latest version and what using it costs. */
    public record RecipeFacts(int version, int actionPoints, int focus, int cooldownRounds) { }

    /** What a statement is about, with the section that has a page for it. */
    public record Subject(String section, String ref, PlayPanels.Text name) { }

    /**
     * What only the page of a fact or rumor has.
     *
     * @param acquisition {@code observed}, {@code told}, {@code read} or {@code inferred}, or null for common knowledge
     * @param informant who told it, or null
     * @param about what it is about, or null when the character knows no such thing
     */
    public record TaleFacts(String acquisition, Link informant, Subject about) { }

    /** A quest that changed how a faction sees the character: {@code better} or {@code worse}, and when it ended. */
    public record Change(Link quest, String effect, PlayPanels.Clock clock) { }

    /** What only the page of a faction has: the quests that changed its view, the latest first. */
    public record FactionFacts(List<Change> changes) { }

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
     * One page. Of the parts from {@code place} to {@code turn} only the one that belongs to its section is there; an ending has none.
     *
     * @param entry its line in the index
     * @param text what the pack tells of it, the epilogue for an ending, or null
     * @param meetings the last fights with an adversary, the newest first
     * @param events what happened with it, the newest first; in a turn the oldest first
     * @param nextBefore cursor of older events, or null
     * @param seen revision up to which the player has read this page before, so that a later event on it is new; null when they never
     *        opened it, and for a turn
     * @param mark the player's bookmark and note, or null for a turn, which has none
     */
    public record Page(PlayPanels.Scope scope, String locale, boolean contentAvailable, String section, Entry entry, PlayPanels.Text text,
            PlaceFacts place, PersonFacts person, ThingFacts thing, RecipeFacts recipe, PlayPanels.Quest quest, TaleFacts tale,
            FactionFacts faction, List<Meeting> meetings, Turn turn, List<Event> events, Long nextBefore, Long seen, BookMarks.Mark mark) {
        /** This page with the part of its section, which is one of the types above. */
        private Page with(Object facts) {
            return new Page(scope, locale, contentAvailable, section, entry, text, only(facts, PlaceFacts.class),
                    only(facts, PersonFacts.class), only(facts, ThingFacts.class), only(facts, RecipeFacts.class),
                    only(facts, PlayPanels.Quest.class), only(facts, TaleFacts.class), only(facts, FactionFacts.class),
                    facts instanceof Fights fights ? fights.meetings() : List.of(), only(facts, Turn.class), events, nextBefore,
                    seen, mark);
        }

        private static <T> T only(Object facts, Class<T> part) {
            return part.isInstance(facts) ? part.cast(facts) : null;
        }
    }

    /** The fights of an adversary, as the part of its page. */
    private record Fights(List<Meeting> meetings) { }
}
