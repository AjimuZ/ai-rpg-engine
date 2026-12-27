package org.rpgengine.panels;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.narration.BondView;
import org.rpgengine.narration.EventStatements;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The turning points of a playthrough (P22.13-A, ADR 0104): the few events the rest of the story rests on, for the player's book and for a
 * model that has lost its conversation.
 *
 * <p><b>Computed, never written down.</b> Whether an event is one follows from its type and its stored values alone ({@link Kind}), so no
 * model chooses them, none can be forgotten, and nothing has to be kept in step with the events. Only {@code PUBLIC} events count. Three
 * kinds have no event of their own: whom the character got to know, and who began or stopped travelling with them. They come from what
 * those people remember ({@code actor_episode}), and only when the character noticed them.
 *
 * <p><b>In the words of the present.</b> People are called what the player calls them now, and things have their public names, like in the
 * {@link Chronicle}. A fact the owner has corrected since is no turning point any more, because its event still has the old words; what
 * became of somebody before the character's eyes stays one, without those words. While the player has romance turned off, nothing of it is
 * told. When the other person has stepped back, no event says so: it is added to the line in which the two became a couple, once the
 * player can know it ({@link BondView}).
 *
 * <p>Everything is read in the caller's transaction, which has authorized the campaign, except {@link #texts}. Nothing is written.
 */
@Service
public class Milestones {
    /** Most turning points {@link #within} gives. */
    public static final int MAX_TOLD = 64;
    /** Longest statement {@link #within} gives, in characters a reader sees; a longer one is cut and says so. */
    public static final int MAX_WORDS = 240;
    /** Longest statement in the book, which the page accepts. */
    static final int MAX_STATEMENT = 1_900;
    /** Longest quotation of a promise. */
    private static final int MAX_TERMS = 400;
    /** How long the quotations in a sentence may be, tried in this order until it fits; 0 leaves them whole. */
    private static final int[] QUOTES = {0, 160, 80, 40};
    /** The fields of an event that quote somebody or name something in the author's or the player's words. */
    private static final List<String> QUOTED = List.of("name", "statement", "outcome", "choice");
    private static final int BATCH = 100;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** Whether a fact was learned by the event and still stands as it was told. */
    private static final String STANDS = "exists(select 1 from knowledge_belief b join knowledge_claim c on c.campaign_id = b.campaign_id "
            + "and c.id = b.claim_id where b.campaign_id = e.campaign_id and b.learned_event_sequence = e.sequence and "
            + "c.superseded_revision is null and %s)";
    /** Whether the player allows romance to be told (ADR 0091). */
    private static final String ROMANCE = "exists(select 1 from campaign_romance r where r.campaign_id = e.campaign_id and r.enabled and "
            + "r.adult_confirmed)";

    /**
     * What makes an event a turning point, with its weight: 3 for what cannot be undone, 2 for what changes how things stand, 1 for what
     * begins something or is worth a line. An event has the first kind that fits it, in this order.
     */
    public enum Kind {
        /** The story reached an ending. */
        ENDING(3, "true", "ENDING_REACHED"),
        /** Somebody died before the character's eyes, or the character learned of it. A rumor of it is none. */
        DEATH(3, "(e.payload ->> 'after' = 'dead' or e.event_type = 'FACT_LEARNED' and " + STANDS.formatted("exists(select 1 from "
                + "actor_life_change l where l.campaign_id = c.campaign_id and l.fact_ref = c.fact_ref and l.status_after = 'DEAD')") + ")",
                "LIFE_CHANGED", "FACT_LEARNED"),
        QUEST_ENDED(3, "true", "QUEST_COMPLETED", "QUEST_FAILED"),
        PROMISE_BROKEN(3, "true", "PROMISE_BROKEN"),
        /** Two became a couple, or promised each other a life together. */
        TOGETHER(3, "e.payload ->> 'answer' = 'yes' and e.payload ->> 'step' in ('together', 'committed') and " + ROMANCE,
                "ROMANCE_ANSWERED"),
        /** The character stepped back. That the other person did is no event; {@link #TOGETHER} says it. */
        PARTED(3, ROMANCE, "ROMANCE_ENDED"),
        /** Somebody was taken captive, freed, went away or came back. */
        LIFE(2, "true", "LIFE_CHANGED"),
        BOND(2, "true", "BOND_DEEPENED"),
        /** A yes on the way to becoming a couple. */
        COURTING(2, "e.payload ->> 'answer' = 'yes' and " + ROMANCE, "ROMANCE_ANSWERED"),
        /** Somebody began to travel with the character. */
        JOINED(2, null),
        /** Somebody stopped travelling with them, and they noticed. */
        LEFT(2, null),
        /** A fact learned in the command that met an objective of a quest the player knows. */
        DISCOVERY(2, STANDS.formatted("true") + " and exists(select 1 from campaign_event q where q.campaign_id = e.campaign_id and "
                + "q.operation_id = e.operation_id and q.event_type = 'QUEST_OBJECTIVE_SATISFIED' and q.visibility = 'PUBLIC')",
                "FACT_LEARNED"),
        /** A contest was decided. */
        CONTEST(2, "e.payload ->> 'result' is not null", "CONTEST_STEP"),
        /** The player decided in an authored moment. */
        CHOICE(2, "e.payload ->> 'choice' is not null", "MOMENT_ENDED"),
        /** A fight was lost. How it went on says more than that it was, so only one of the two events counts. */
        DEFEAT(2, "(e.event_type = 'DEFEAT_SUFFERED' or e.payload ->> 'outcome' in ('DEFEAT', 'PLAYER_SURRENDER') and not exists(select 1 "
                + "from campaign_event d where d.campaign_id = e.campaign_id and d.operation_id = e.operation_id and d.event_type = "
                + "'DEFEAT_SUFFERED' and d.visibility = 'PUBLIC'))", "DEFEAT_SUFFERED", "ENCOUNTER_SETTLED"),
        PROMISE_KEPT(2, "true", "PROMISE_KEPT"),
        /**
         * The first thing that happened between the character and somebody. What only became of them before the character's eyes is none.
         * Somebody the character had already talked with before people began to remember has none either, because nobody knows when it was.
         */
        MET(1, null),
        PROMISE_MADE(1, "true", "PROMISE_MADE"),
        PROMISE_RELEASED(1, "true", "PROMISE_RELEASED"),
        QUEST_BEGUN(1, "true", "QUEST_ACCEPTED"),
        /** A fight ended in any other way. */
        FIGHT(1, "e.payload ->> 'outcome' not in ('DEFEAT', 'PLAYER_SURRENDER')", "ENCOUNTER_SETTLED"),
        LEVEL(1, "true", "LEVEL_GAINED");

        private final int weight;
        private final String condition;
        private final List<String> types;

        /**
         * @param condition on {@code campaign_event e}, or null for a kind that people remember and no event says
         * @param types event types it can be
         */
        Kind(int weight, String condition, String... types) {
            this.weight = weight;
            this.condition = condition;
            this.types = List.of(types);
        }

        /** @return 1 to 3, the heaviest told first when there is no room for all */
        public int weight() {
            return weight;
        }

        private boolean remembered() {
            return condition == null;
        }
    }

    /** Every event type that can be a turning point. */
    private static final String[] TYPES = Arrays.stream(Kind.values()).flatMap(kind -> kind.types.stream()).distinct()
            .toArray(String[]::new);
    /** One row for each turning point: its event, its kind and, for the kinds people remember, who. Four parameters. */
    private static final String MARKS = "select e.sequence, case " + Arrays.stream(Kind.values()).filter(kind -> !kind.remembered())
            .map(kind -> "when e.event_type in (" + kind.types.stream().map(type -> "'" + type + "'").collect(Collectors.joining(", "))
                    + ") and " + kind.condition + " then '" + kind.name() + "'").collect(Collectors.joining(" "))
            + " end as kind, cast(null as uuid) as person from campaign_event e where e.campaign_id = ? and e.visibility = 'PUBLIC' and "
            + "e.event_type = any(cast(? as text[])) union all select f.sequence, 'MET', f.actor_id from (select p.campaign_id, "
            + "p.actor_id, min(p.event_sequence) as sequence, min(p.episode_revision) as revision from actor_episode p where p.campaign_id "
            + "= ? and p.noticed and p.role = 'TARGET' and p.kind not in ('TAKEN', 'FREED', 'WENT_AWAY', 'CAME_BACK') group by "
            + "p.campaign_id, p.actor_id) f where not exists(select 1 from campaign_event s where s.campaign_id = f.campaign_id and "
            + "s.visibility = 'PUBLIC' and s.event_type = 'SPEECH_DELIVERED' and s.state_revision < f.revision and "
            + "cast(f.actor_id as text) in (s.payload ->> 'recipientActorId', s.payload ->> 'speakerActorId')) union all "
            + "select p.event_sequence, p.kind, p.actor_id from actor_episode p "
            + "where p.campaign_id = ? and p.noticed and p.kind in ('JOINED', 'LEFT')";
    private static final String WEIGHT = "case k.kind " + Arrays.stream(Kind.values()).map(kind -> "when '" + kind.name() + "' then "
            + kind.weight).collect(Collectors.joining(" ")) + " end";
    /** One row for each event with a turning point. Further parameters: campaign, revision, first event, cursor, limit. */
    private static final String EVENTS = "select e.sequence, e.operation_id, e.event_type, e.event_version, e.state_revision, "
            + "e.world_time_seconds, e.payload::text, array_agg(m.kind order by m.weight desc, m.kind, m.person), "
            + "array_agg(cast(m.person as text) order by m.weight desc, m.kind, m.person), case when e.event_type = 'PROMISE_MADE' then "
            + "(select c.terms from actor_commitment c where c.campaign_id = e.campaign_id and c.made_event_sequence = e.sequence order by "
            + "c.id limit 1) end, count(*) over (), e.event_type = 'LIFE_CHANGED' and exists(select 1 from knowledge_belief b join "
            + "knowledge_claim c on c.campaign_id = b.campaign_id and c.id = b.claim_id where b.campaign_id = e.campaign_id and "
            + "b.learned_event_sequence = e.sequence and c.superseded_revision is not null) from (select k.sequence, k.kind, k.person, "
            + WEIGHT + " as weight from (" + MARKS
            + ") k where k.kind is not null) m join campaign_event e on e.sequence = m.sequence where e.campaign_id = ? and "
            + "e.state_revision <= ? and e.sequence >= ? and e.sequence < ? group by e.id order by ";

    private final JdbcTemplate jdbc;
    private final PanelContents contents;

    /**
     * @param jdbc JDBC access joined to the caller's snapshot
     * @param contents pinned content cache
     */
    Milestones(JdbcTemplate jdbc, PanelContents contents) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.contents = Objects.requireNonNull(contents, "contents");
    }

    /** The public names of a campaign's pinned content, or none when it cannot be loaded. */
    public static final class Texts {
        /** No names: everything keeps its identity. */
        public static final Texts NONE = new Texts(null);
        private final PanelContent content;

        private Texts(PanelContent content) {
            this.content = content;
        }
    }

    /**
     * One turning point.
     *
     * @param sequence event it comes from
     * @param revision revision of its commit
     * @param seconds world time
     * @param weight 1 to 3
     * @param statement one line of at most {@value #MAX_WORDS} characters in the asked language, with quotations in their own
     */
    public record Milestone(long sequence, long revision, long seconds, int weight, String statement) { }

    /**
     * The turning points that matter most.
     *
     * @param list the heaviest first and among equals the newest, at most {@value #MAX_TOLD}
     * @param total how many of the events asked for have one, those that no sentence can tell included
     */
    public record Told(List<Milestone> list, int total) {
        /** Freeze the list. */
        public Told {
            list = List.copyOf(list);
        }
    }

    /**
     * Load the names before the caller opens its snapshot, because compiling a pack must not hold it open.
     *
     * @param adventure adventure owning the campaign
     * @param campaign campaign the caller authorized
     * @return the names of the revision it is pinned to
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Texts texts(UUID adventure, UUID campaign) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("names are loaded before the snapshot");
        }
        return jdbc.query("select content_revision_id from campaign where id = ? and adventure_id = ?", (row, index) ->
                row.getObject(1, UUID.class), campaign, adventure).stream().findFirst().flatMap(revision -> contents.load(adventure,
                        revision)).map(Texts::new).orElse(Texts.NONE);
    }

    /**
     * Read the turning points for a model.
     *
     * @param campaign campaign the caller authorized for an audience that may read every public event
     * @param locale language of the sentences
     * @param revision revision being told; later events are not read
     * @param texts from {@link #texts}
     * @param names what the audience calls some people of the campaign
     * @return the turning points, possibly none
     */
    public Told within(UUID campaign, SupportedLocale locale, long revision, Texts texts,
            Function<Collection<UUID>, Map<UUID, String>> names) {
        return within(campaign, locale, revision, 1, Long.MAX_VALUE, texts, names);
    }

    /**
     * Read the turning points of one stretch of events for a model, under the same rules.
     *
     * @param from first event sequence
     * @param before the event sequence after the last one
     */
    public Told within(UUID campaign, SupportedLocale locale, long revision, long from, long before, Texts texts,
            Function<Collection<UUID>, Map<UUID, String>> names) {
        UUID player = jdbc.queryForList("select actor_id from campaign_creation where campaign_id = ?", UUID.class, campaign).stream()
                .findFirst().orElse(null);
        var rows = rows(campaign, revision, from, before, "max(m.weight) desc, e.sequence desc", MAX_TOLD);
        var called = names.apply(people(rows, player));
        var voice = new Voice(new EventWording(locale, texts.content, called.get(player), fights(campaign, rows)), called, player,
                stepped(campaign, player, texts.content, rows, called.keySet()));
        return new Told(rows.stream().flatMap(row -> state(row, voice, MAX_WORDS).map(statement -> new Milestone(row.sequence(),
                row.revision(), row.seconds(), row.marks().getFirst().kind().weight(), statement)).stream()).toList(),
                rows.isEmpty() ? 0 : rows.getFirst().total());
    }

    /**
     * Read some of the turning points for the book, the newest first, like {@link Chronicle#read}. One event is one line, whatever it is a
     * turning point for.
     *
     * @param teller whose past
     * @param before exclusive cursor, or null for the newest
     * @param limit most lines
     * @param wanted which of the sentences are kept
     * @return the part
     */
    Chronicle.Part part(Chronicle.Teller teller, Long before, int limit, Predicate<Chronicle.Line> wanted) {
        var lines = new ArrayList<Chronicle.Line>();
        long cursor = before == null ? Long.MAX_VALUE : before;
        int examined = 0;
        boolean more = true;
        while (more && lines.size() < limit && examined < Chronicle.MAX_SCAN) {
            var rows = rows(teller.campaign(), teller.revision(), 1, cursor, "e.sequence desc", BATCH);
            var called = KnownNames.of(jdbc, teller.campaign(), teller.player(), people(rows, teller.player()));
            var voice = new Voice(new EventWording(teller.locale(), teller.content(), teller.hero(), fights(teller.campaign(), rows)),
                    called, teller.player(), stepped(teller.campaign(), teller.player(), teller.content(), rows, called.keySet()));
            int read = 0;
            for (Row row : rows) {
                read++;
                cursor = row.sequence();
                state(row, voice, MAX_STATEMENT).map(statement -> new Chronicle.Line(row.sequence(), row.operation(),
                        row.type(), row.revision(), row.seconds(), statement)).filter(wanted).ifPresent(lines::add);
                if (lines.size() == limit) {
                    break;
                }
            }
            examined += read;
            // The total counts every event before the cursor this batch was asked with.
            more = !rows.isEmpty() && rows.getFirst().total() > read;
        }
        return new Chronicle.Part(List.copyOf(lines), more ? cursor : null);
    }

    /** Read events with a turning point from one event on and before another, in an order written in this class. */
    private List<Row> rows(UUID campaign, long revision, long from, long before, String order, int limit) {
        return jdbc.query(EVENTS + order + " limit ?", (row, index) -> {
            var kinds = (String[]) row.getArray(8).getArray();
            var people = (String[]) row.getArray(9).getArray();
            var marks = new ArrayList<Mark>();
            for (int mark = 0; mark < kinds.length; mark++) {
                marks.add(new Mark(Kind.valueOf(kinds[mark]), people[mark] == null ? null : UUID.fromString(people[mark])));
            }
            return new Row(row.getLong(1), row.getObject(2, UUID.class), row.getString(3), row.getInt(4), row.getLong(5), row.getLong(6),
                    JSON.readTree(row.getString(7)), List.copyOf(marks), row.getString(10), row.getInt(11), row.getBoolean(12));
        }, campaign, TYPES, campaign, campaign, campaign, revision, from, before, limit);
    }

    /** Everybody the sentences of some events can name. */
    private static Collection<UUID> people(List<Row> rows, UUID player) {
        var people = new LinkedHashSet<UUID>();
        if (player != null) {
            people.add(player);
        }
        rows.forEach(row -> {
            people.addAll(EventStatements.referencedActors(row.payload()));
            row.marks().stream().map(Mark::person).filter(Objects::nonNull).forEach(people::add);
        });
        return people;
    }

    private Map<String, String> fights(UUID campaign, List<Row> rows) {
        return Chronicle.fights(jdbc, campaign, rows.stream().map(Row::payload).toList());
    }

    /** Whoever became a couple with the character in one of these events and has stepped back since, as far as the player can know it. */
    private Set<UUID> stepped(UUID campaign, UUID player, PanelContent content, List<Row> rows, Collection<UUID> known) {
        var stepped = new HashSet<UUID>();
        if (content != null && player != null) {
            rows.stream().filter(Row::couple).map(row -> person(row.payload(), "counterpartyActorId", known)).filter(Objects::nonNull)
                    .distinct().filter(person -> BondView.about(jdbc, campaign, player, content.bonds(), person).filter(bond ->
                            "left".equals(bond.standing().romance())).isPresent()).forEach(stepped::add);
        }
        return stepped;
    }

    /**
     * Say in one text what an event was a turning point for, or nothing when it cannot be said faithfully. The sentences that stand at the
     * end are often the reason why it is one, so a text that is too long first loses parts of its quotations.
     */
    private static Optional<String> state(Row row, Voice voice, int most) {
        var added = new ArrayList<String>();
        String hero = voice.names().get(voice.player());
        // Somebody is met before they travel along, also when one event did both.
        for (Mark mark : row.marks().stream().sorted(Comparator.comparing(mark -> mark.kind() != Kind.MET)).toList()) {
            String person = mark.person() == null ? null : voice.names().get(mark.person());
            if (hero != null && person != null) {
                added.add(remembered(mark.kind(), voice.wording().locale(), hero, person));
            }
        }
        if (row.couple()) {
            UUID person = person(row.payload(), "counterpartyActorId", voice.stepped());
            if (person != null) {
                added.add(voice.wording().locale() == SupportedLocale.IT ? "Ora è finita, per scelta di " + voice.names().get(person) + "."
                        : "It is over now, as " + voice.names().get(person) + " chose.");
            }
        }
        String rest = String.join(" ", added);
        String said = "";
        if (row.marks().stream().anyMatch(mark -> mark.person() == null)) {
            int room = Math.max(most - (rest.isEmpty() ? 0 : length(rest) + 1), most / 2);
            for (int quote : QUOTES) {
                said = said(row, voice, quote).orElse("");
                if (length(said) <= room) {
                    break;
                }
            }
            said = brief(said, room);
        }
        String text = said.isEmpty() || rest.isEmpty() ? said + rest : said + " " + rest;
        return text.isEmpty() ? Optional.empty() : Optional.of(brief(text, most));
    }

    /** What the event itself says, with quotations of at most so many characters, or whole for 0. */
    private static Optional<String> said(Row row, Voice voice, int quote) {
        JsonNode payload = quote == 0 ? row.payload() : shortened(row.payload(), quote);
        if (row.corrected()) {
            return EventStatements.life(voice.wording().locale(), payload, voice.names());
        }
        return promised(row, voice, quote == 0 ? MAX_TERMS : quote).or(() -> voice.wording().state(row.type(), row.version(), payload,
                voice.names()));
    }

    /**
     * Cut what an event quotes, so that the sentence made of it keeps its end.
     *
     * @param payload stored payload, which does not change
     * @param quote most characters of each quotation
     * @return a payload that says the same in fewer words; what gave offence in a contest is left out
     */
    static JsonNode shortened(JsonNode payload, int quote) {
        if (!(payload instanceof ObjectNode whole)) {
            return payload;
        }
        ObjectNode copy = whole.deepCopy();
        for (String field : QUOTED) {
            if (copy.path(field).isString()) {
                copy.put(field, brief(copy.path(field).asString(), quote));
            }
        }
        copy.remove("offence");
        return copy;
    }

    /** What the character promised in speech: its event does not hold the words, which stand in the speech before it. */
    private static Optional<String> promised(Row row, Voice voice, int quote) {
        if (row.terms() == null || row.payload().path("statement").isString()) {
            return Optional.empty();
        }
        UUID debtor = person(row.payload(), "debtorActorId", voice.names().keySet());
        UUID creditor = person(row.payload(), "creditorActorId", voice.names().keySet());
        return debtor == null || creditor == null ? Optional.empty() : Optional.of(voice.names().get(debtor)
                + (voice.wording().locale() == SupportedLocale.IT ? " promette a " : " promises ") + voice.names().get(creditor) + ": \""
                + brief(row.terms(), quote) + "\"");
    }

    /** Whom a field of a payload names, or null when it is none of these people. */
    private static UUID person(JsonNode payload, String field, Collection<UUID> known) {
        String person = payload.path(field).asString(null);
        return known.stream().filter(id -> id.toString().equals(person)).findFirst().orElse(null);
    }

    private static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    /** Word what no event says. */
    private static String remembered(Kind kind, SupportedLocale locale, String hero, String person) {
        boolean it = locale == SupportedLocale.IT;
        return switch (kind) {
            case MET -> it ? hero + " fa conoscenza con " + person + "." : hero + " gets to know " + person + ".";
            case JOINED -> it ? person + " ora viaggia con " + hero + "." : person + " now travels with " + hero + ".";
            case LEFT -> it ? person + " non viaggia più con " + hero + "." : person + " no longer travels with " + hero + ".";
            default -> throw new IllegalArgumentException("an event says it: " + kind);
        };
    }

    /**
     * Make one line of a text, cut after a word when it is too long.
     *
     * @param text any text
     * @param most most characters a reader sees
     * @return the line, ending in an ellipsis when something is missing
     */
    static String brief(String text, int most) {
        String line = Stream.of(text.split("[\\s\\p{Cntrl}]+")).filter(word -> !word.isEmpty()).collect(Collectors.joining(" "));
        if (length(line) <= most) {
            return line;
        }
        int end = line.offsetByCodePoints(0, most - 1);
        int space = line.lastIndexOf(' ', end);
        return line.substring(0, space >= end / 2 ? space : end) + "…";
    }

    /** What an event is a turning point for; the person is null for a kind an event says. */
    private record Mark(Kind kind, UUID person) { }

    /**
     * An event with everything it is a turning point for, the heaviest first, how many such events there are, and whether its words about
     * what became of somebody were corrected since.
     */
    private record Row(long sequence, UUID operation, String type, int version, long revision, long seconds, JsonNode payload,
            List<Mark> marks, String terms, int total, boolean corrected) {
        /** Whether two became a couple in it. */
        boolean couple() {
            return marks.stream().anyMatch(mark -> mark.kind() == Kind.TOGETHER);
        }
    }

    /** What the sentences about some events need: their wording, what people are called, whose story it is, and who has stepped back. */
    private record Voice(EventWording wording, Map<UUID, String> names, UUID player, Set<UUID> stepped) { }
}
