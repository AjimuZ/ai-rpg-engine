package org.rpgengine.panels;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.rpgengine.characters.CharacterRuleViolation;
import org.rpgengine.characters.CharacterService;
import org.rpgengine.commands.Promises;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeView;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.narration.BondView;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestRules;
import org.rpgengine.quests.QuestStatus;
import org.rpgengine.rules.CharacterSheet;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The player panels and journal of one campaign (P10.5): clock, character sheet, conditions, resources,
 * abilities, inventory with worn equipment, discovered quests, discoveries and promises, bonds with people (P22.7-C), and the
 * history of public events, all at one committed state revision.
 *
 * <p><b>Consistency.</b> Every canonical row is read in one read-only repeatable-read snapshot after the
 * owner, adventure and campaign scope is authorized, so a panel can never mix two revisions. The pinned
 * pack (names, secret flags, rarity, derived-statistic formulas) is loaded before the snapshot from the
 * immutable sealed revision, which is why a campaign's content revision is read once beforehand: it is
 * frozen for the life of the campaign.
 *
 * <p><b>Reads are free.</b> Nothing here writes a row, draws a random number, starts a job or advances
 * the clock; repeating a read is always safe and returns identical bytes until a command commits.
 *
 * <p><b>What a panel may show.</b> Values come from stored rows and the recomputed sheet; text comes only
 * from public pack text. Quests are listed once discovered; a hidden background quest stays out until its
 * ending is committed (the same rule that keeps its events internal). Events come from the {@code PUBLIC}
 * log only and are worded by {@link Chronicle} in the campaign's narrative language, with public names in
 * place of identities, so internal events, hidden definitions and raw payloads never reach a panel. When the pinned content cannot be
 * loaded the panels still show numbers and identifiers but no names or quests, and report
 * {@link Panels#contentAvailable()} as false. Bonds are what {@link BondView} lets the player know.
 *
 * <p><b>Growth and loot (P13.6-F).</b> {@link GrowthPanels} adds what the player reached and can buy, and the items defeated
 * opponents left here. Both keys are absent for content that declares neither, so its replies keep their bytes. The same holds for the
 * words of the adventure's calendar and for what is coming (P22.10).
 *
 * <p><b>Bounds.</b> Each list holds at most {@value #MAX_ROWS} rows (more fails the read instead of
 * truncating), the journal returns at most {@value #MAX_EVENT_PAGE} events per page, and discoveries and promises are capped at
 * {@value #MAX_KNOWLEDGE} newest entries with the full count reported.
 */
@Service
public class PlayPanels {
    /** Rows per canonical list; one more row fails the read. */
    static final int MAX_ROWS = 1000;
    /** Most journal events one page returns. */
    public static final int MAX_EVENT_PAGE = 100;
    /** Page size when the caller names none. */
    public static final int DEFAULT_EVENT_PAGE = 25;
    /** Most dated events and most deadlines listed among what is coming. */
    static final int MAX_AHEAD = 5;
    static final int MAX_DEADLINES = 3;
    /** Most discoveries and most promises listed. */
    static final int MAX_KNOWLEDGE = 100;
    private static final TypeReference<TreeMap<String, Integer>> NUMBERS = new TypeReference<>() { };
    private static final Set<QuestStatus> ENDED = Set.of(QuestStatus.COMPLETED, QuestStatus.FAILED);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate snapshot;
    private final PanelContents contents;
    private final CharacterService characters;
    private final KnowledgeView knowledge;
    private final Chronicle chronicle;
    private final JsonMapper json = JsonMapper.builder().build();

    /**
     * @param jdbc storage
     * @param manager transaction manager
     * @param contents pinned content cache
     * @param characters sheet and equipment reader
     * @param knowledge typed audience knowledge reader
     */
    PlayPanels(JdbcTemplate jdbc, PlatformTransactionManager manager, PanelContents contents,
            CharacterService characters, KnowledgeView knowledge) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.contents = Objects.requireNonNull(contents, "contents");
        this.characters = Objects.requireNonNull(characters, "characters");
        this.knowledge = Objects.requireNonNull(knowledge, "knowledge");
        chronicle = new Chronicle(jdbc);
        snapshot = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        snapshot.setTimeout(30);
    }

    /**
     * Read the panels of one owned campaign.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param before exclusive journal cursor: only events with a lower sequence are listed; null starts at the newest
     * @param eventLimit journal page size, 1 to {@value #MAX_EVENT_PAGE}
     * @return the panels at one committed revision
     * @throws ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalArgumentException for an invalid page size or cursor
     * @throws IllegalStateException inside an ambient transaction, or when a list exceeds {@value #MAX_ROWS} rows
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Panels read(UUID owner, UUID adventure, UUID campaign, Long before, int eventLimit) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(adventure, "adventure");
        Objects.requireNonNull(campaign, "campaign");
        if (eventLimit < 1 || eventLimit > MAX_EVENT_PAGE || (before != null && before < 1)) {
            throw new IllegalArgumentException("invalid journal page");
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("panels require an independent snapshot");
        }
        var pinned = jdbc.query("select c.content_revision_id from campaign c join adventure_workspace w on w.id = "
                + "c.adventure_id where c.id = ? and c.adventure_id = ? and w.owner_id = ?",
                (row, index) -> row.getObject(1, UUID.class), campaign, adventure, owner);
        if (pinned.isEmpty()) {
            throw new ScopeUnavailable();
        }
        PanelContent content = contents.load(adventure, pinned.getFirst()).orElse(null);
        return Objects.requireNonNull(snapshot.execute(status -> assemble(owner, adventure, campaign, content, before,
                eventLimit)));
    }

    /** Authorize the scope again inside the snapshot and read every part of the panels. */
    private Panels assemble(UUID owner, UUID adventure, UUID campaign, PanelContent content, Long before, int limit) {
        jdbc.execute("set local statement_timeout = '10s'");
        var heads = jdbc.query("select c.content_revision_id, c.state_revision, c.world_time_seconds, "
                + "coalesce(p.narrative_locale, w.source_locale), c.mode = 'EXPLORATION' from campaign c "
                + "join adventure_workspace w on w.id = c.adventure_id "
                + "left join presentation_campaign_settings p on p.campaign_id = c.id where c.id = ? and "
                + "c.adventure_id = ? and w.owner_id = ?", (row, index) -> new Object[] {row.getObject(1, UUID.class),
                        row.getLong(2), row.getLong(3), row.getString(4), row.getBoolean(5)}, campaign, adventure, owner);
        if (heads.isEmpty()) {
            throw new ScopeUnavailable();
        }
        Object[] head = heads.getFirst();
        long revision = (long) head[1];
        SupportedLocale locale = SupportedLocale.fromTag((String) head[3]);
        Scope scope = new Scope(adventure, campaign, (UUID) head[0], revision);
        Clock clock = Clock.of(WorldClock.read((long) head[2]));
        Calendar calendar = content == null || content.calendar() == null ? null
                : Calendar.of(content.calendar(), clock.seconds(), locale);
        var players = jdbc.query("select a.id, a.display_name, a.location_id, s.attributes::text, s.skills::text, "
                + "s.role, a.definition_id from campaign_creation cc "
                + "join actor a on a.campaign_id = cc.campaign_id and a.id = cc.actor_id "
                + "join character_state s on s.campaign_id = a.campaign_id and s.actor_id = a.id "
                + "where cc.adventure_id = ? and cc.campaign_id = ?", (row, index) -> new Object[] {
                        row.getObject(1, UUID.class), row.getString(2), row.getString(3), row.getString(4),
                        row.getString(5), row.getString(6), row.getString(7)}, adventure, campaign);
        Journal journal = journal(new Chronicle.Teller(campaign, players.isEmpty() ? null : (UUID) players.getFirst()[0],
                players.isEmpty() ? null : (String) players.getFirst()[1], revision, locale, content), before, limit);
        if (players.isEmpty()) {
            // A legacy campaign has no creation-bound player: only the clock and public history exist.
            return new Panels(scope, locale.tag(), content != null, clock, null, List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(), Knowledge.EMPTY, List.of(), journal, null, null, calendar,
                    Coming.of(content, clock.seconds(), List.of(), locale));
        }
        Object[] row = players.getFirst();
        UUID player = (UUID) row[0];
        String here = (String) row[2];
        Map<String, Integer> baseAttributes = numbers((String) row[3]);
        Map<String, Integer> baseSkills = numbers((String) row[4]);
        CharacterSheet sheet = null;
        if (content != null) {
            try {
                sheet = characters.sheet(campaign, player, content.characters());
            } catch (CharacterRuleViolation unavailable) {
                // An actor whose profile the pinned rules do not know keeps its stored base values.
                sheet = null;
            }
        }
        var attributes = new ArrayList<Stat>();
        for (var entry : baseAttributes.entrySet()) {
            long effective = sheet == null ? entry.getValue() : sheet.attributes().getOrDefault(entry.getKey(),
                    (long) entry.getValue());
            attributes.add(new Stat(entry.getKey(), name(content, locale, "attributes", entry.getKey()), entry.getValue(),
                    effective));
        }
        var skills = new ArrayList<Skill>();
        for (var entry : baseSkills.entrySet()) {
            skills.add(new Skill(entry.getKey(), definitionName(content, locale, entry.getKey()), entry.getValue()));
        }
        var derived = new ArrayList<Derived>();
        if (sheet != null) {
            sheet.derived().forEach((key, value) -> derived.add(new Derived(key, value)));
        }
        Place place = here == null ? null : new Place(here, definitionName(content, locale, here));
        var character = new Character(player, (String) row[1], (String) row[5], place, attributes, skills, derived);
        var resources = bounded(jdbc.query("select resource_key, minimum_value, current_value, maximum_value from "
                + "actor_resource where campaign_id = ? and actor_id = ? order by resource_key limit ?",
                (rs, n) -> new Resource(rs.getString(1), name(content, locale, "resources", rs.getString(1)),
                        rs.getLong(2), rs.getLong(3), rs.getLong(4)), campaign, player, MAX_ROWS + 1));
        var conditions = bounded(jdbc.query("select condition_id, stacks, remaining_rounds from actor_condition where "
                + "campaign_id = ? and actor_id = ? order by condition_id limit ?", (rs, n) -> new Condition(
                        rs.getString(1), definitionName(content, locale, rs.getString(1)), rs.getInt(2), rs.getInt(3)),
                campaign, player, MAX_ROWS + 1));
        var abilities = bounded(jdbc.query("select definition_id, rank from learned_ability where campaign_id = ? and "
                + "actor_id = ? order by definition_id limit ?", (rs, n) -> new Ability(rs.getString(1),
                        definitionName(content, locale, rs.getString(1)), rs.getInt(2)), campaign, player, MAX_ROWS + 1));
        var worn = characters.equipment(campaign, player);
        Map<UUID, CharacterService.Equipped> wornById = new HashMap<>();
        worn.forEach(item -> wornById.put(item.itemInstanceId(), item));
        var inventory = bounded(jdbc.query("select id, definition_id, quantity from item_instance where campaign_id = ? "
                + "and actor_id = ? order by definition_id, id limit ?", (rs, n) -> {
                    String definition = rs.getString(2);
                    UUID id = rs.getObject(1, UUID.class);
                    String rarity = content == null || content.characters().items().get(definition) == null ? null
                            : content.characters().items().get(definition).rarity();
                    return new Item(id, definition, definitionName(content, locale, definition), rs.getInt(3), rarity,
                            rarity == null ? null : name(content, locale, "tiers", rarity),
                            wornById.containsKey(id) ? wornById.get(id).slot() : null);
                }, campaign, player, MAX_ROWS + 1));
        var equipment = new ArrayList<Worn>();
        for (var item : worn) {
            equipment.add(new Worn(item.itemInstanceId(), item.definitionId(),
                    definitionName(content, locale, item.definitionId()), item.slot(), item.hands()));
        }
        var known = knowledge(campaign, player, revision, content);
        return new Panels(scope, locale.tag(), content != null, clock, character, resources, conditions, abilities,
                inventory, equipment, quests(campaign, player, content, locale, revision),
                known, bonds(campaign, player, content, locale), journal,
                GrowthPanels.growth(jdbc, campaign, player, (String) row[6], content, locale),
                GrowthPanels.loot(jdbc, campaign, here, (boolean) head[4], content, locale), calendar,
                Coming.of(content, clock.seconds(), known.promises(), locale));
    }

    /** The bonds the player knows of; without loadable content nothing says what a stored bond means, so none is listed. */
    private List<Bond> bonds(UUID campaign, UUID player, PanelContent content, SupportedLocale locale) {
        if (content == null) {
            return List.of();
        }
        var bonds = BondView.all(jdbc, campaign, player, content.bonds());
        var names = KnownNames.of(jdbc, campaign, player, bonds.stream().map(bond -> bond.standing().person()).toList());
        return bonds.stream().map(bond -> bond(bond, names.get(bond.standing().person()), content, locale)).toList();
    }

    /**
     * Tell one bond with the public names of quests and items.
     *
     * @param bond what the player may know of it
     * @param name what the player calls the person
     * @param content pinned content
     * @param locale narrative language
     * @return the bond as a page shows it
     */
    static Bond bond(BondView.Bond bond, String name, PanelContent content, SupportedLocale locale) {
        var standing = bond.standing();
        var stage = standing.stage() == null ? null : new Text(standing.stage().name(), standing.stage().locale(),
                !standing.stage().locale().equals(locale.tag()));
        return new Bond(standing.person(), name, standing.companion(), stage, standing.strained(), standing.romance(),
                bond.reasons().stream().map(reason -> new BondReason(reason.cause().token(),
                        reason.effect().name().toLowerCase(Locale.ROOT), reason.quest(), reason.quest() == null ? null
                                : definitionName(content, locale, reason.quest()),
                        Clock.of(WorldClock.read(reason.worldSeconds())))).toList(),
                bond.tastes().stream().map(taste -> new Taste(taste.item(), definitionName(content, locale, taste.item()),
                        taste.taste().token())).toList());
    }

    /**
     * Discovered quests with their objectives and outcome. A stored quest the pinned rules no longer know, an
     * undiscovered quest and a hidden background quest that has not ended are left out; without loadable
     * content no quest can be classified, so none is listed. An objective that asks a question carries its answer once it is
     * met (P22.12-C).
     */
    List<Quest> quests(UUID campaign, UUID player, PanelContent content, SupportedLocale locale, long revision) {
        if (content == null) {
            return List.of();
        }
        var stored = new HashMap<String, Object[]>();
        bounded(jdbc.query("select quest_id, status, outcome_id, updated_revision from quest_state where "
                + "campaign_id = ? and updated_revision <= ? order by quest_id limit ?",
                (rs, n) -> new Object[] {rs.getString(1), QuestStatus.parse(rs.getString(2)).orElseThrow(),
                        rs.getString(3), rs.getLong(4)}, campaign, revision, MAX_ROWS + 1))
                .forEach(row -> stored.put((String) row[0], row));
        var satisfied = new HashSet<String>();
        jdbc.query("select quest_id, objective_id from quest_objective where campaign_id = ? and satisfied_revision <= ?",
                rs -> {
                    satisfied.add(rs.getString(1) + "\u0000" + rs.getString(2));
                }, campaign, revision);
        var answers = answers(campaign, player, content, locale, revision);
        var result = new ArrayList<Quest>();
        // Rules are visited in identity order. A quest without a row has not been evaluated yet and stands at its
        // initial status, so one that starts available is discovered from the first revision on.
        for (QuestRules.Quest rule : content.quests().quests().values()) {
            String id = rule.id();
            Object[] state = stored.getOrDefault(id, new Object[] {id, rule.initial(), null, 0L});
            QuestStatus status = (QuestStatus) state[1];
            if (status == QuestStatus.UNDISCOVERED || (rule.secret() && !ENDED.contains(status))) {
                continue;
            }
            var objectives = new ArrayList<Objective>();
            if (status != QuestStatus.AVAILABLE) {
                for (var objective : rule.objectives()) {
                    boolean met = satisfied.contains(id + "\u0000" + objective.id());
                    objectives.add(new Objective(objective.id(),
                            content.text(locale, id, "/objectives/" + objective.id() + "/description").orElse(null),
                            objective.optional(), met, met && objective.discovery() != null ? answers.get(objective.discovery()) : null));
                }
            }
            Outcome outcome = null;
            if (state[2] != null) {
                String outcomeId = (String) state[2];
                var rules = rule.outcomes().stream().filter(candidate -> candidate.id().equals(outcomeId)).findFirst();
                if (rules.isPresent()) {
                    var rewards = new ArrayList<Reward>();
                    rules.get().rewards().forEach(reward -> rewards.add(new Reward(reward.item(),
                            definitionName(content, locale, reward.item()), reward.quantity())));
                    outcome = new Outcome(outcomeId, rules.get().kind().wire(),
                            content.text(locale, id, "/outcomes/" + outcomeId + "/description").orElse(null), rewards);
                }
            }
            result.add(new Quest(id, content.name(locale, id).orElse(null),
                    content.text(locale, id, "/summary").orElse(null), status.wire(), (long) state[3], objectives, outcome));
        }
        return List.copyOf(result);
    }

    /**
     * What the character knows of the facts the quests ask for, as the playthrough keeps it: a fact the world corrected answers nothing.
     *
     * @return the statements by pack fact
     */
    private Map<String, Text> answers(UUID campaign, UUID player, PanelContent content, SupportedLocale locale, long revision) {
        String[] asked = content.quests().quests().values().stream().flatMap(quest -> quest.objectives().stream())
                .map(QuestRules.Objective::discovery).filter(Objects::nonNull).distinct().toArray(String[]::new);
        var answers = new HashMap<String, Text>();
        if (asked.length > 0 && player != null) {
            jdbc.query("select c.fact_ref, c.statement, c.statement_locale from knowledge_belief b join knowledge_claim c on "
                    + "c.campaign_id = b.campaign_id and c.id = b.claim_id where b.campaign_id = ? and b.holder_actor_id = ? and "
                    + "b.stance = 'KNOWS' and b.superseded_revision is null and c.superseded_revision is null and "
                    + "b.learned_revision <= ? and c.statement is not null and c.fact_ref = any(cast(? as text[]))", rs -> {
                        answers.put(rs.getString(1), new Text(rs.getString(2), rs.getString(3), !locale.tag().equals(rs.getString(3))));
                    }, campaign, player, revision, asked);
        }
        return answers;
    }

    /** What the player knows and has promised, from the typed records only, newest first and capped. */
    private Knowledge knowledge(UUID campaign, UUID player, long revision, PanelContent content) {
        var audience = knowledge.forActorWithin(campaign, player);
        var people = new LinkedHashSet<UUID>();
        audience.beliefs().stream().map(KnowledgeView.HeldBelief::informantId).filter(Objects::nonNull).forEach(people::add);
        audience.commitments().forEach(commitment -> {
            people.add(commitment.debtorId());
            people.add(commitment.creditorId());
        });
        var names = KnownNames.of(jdbc, campaign, player, people);
        var found = new ArrayList<Discovery>();
        for (var belief : audience.beliefs()) {
            if (belief.claim().statement() != null) {
                found.add(new Discovery(belief.claim().claimId(), belief.stance().name(), belief.acquisition().name(),
                        belief.informantId() == null ? null : names.get(belief.informantId()),
                        belief.claim().statement(), belief.claim().statementLocale(), belief.learnedRevision(),
                        belief.learnedWorldTime()));
            }
        }
        for (var common : audience.common()) {
            if (common.claim().statement() != null) {
                found.add(new Discovery(common.claim().claimId(), "COMMON", null, null, common.claim().statement(),
                        common.claim().statementLocale(), common.establishedRevision(), 0));
            }
        }
        found.sort(Comparator.comparingLong(Discovery::learnedRevision).reversed()
                .thenComparing(Discovery::claimId));
        var promises = new ArrayList<Promise>();
        var debts = content == null || audience.commitments().isEmpty() ? Set.<UUID>of() : Promises.debts(jdbc, campaign, player);
        for (var commitment : audience.commitments()) {
            String direction = commitment.debtorId().equals(player) ? "YOU_OWE"
                    : commitment.creditorId().equals(player) ? "OWED_TO_YOU" : "BETWEEN_OTHERS";
            // The engine settles only a promise the player owes, and only the pinned rules say whether its subject is a quest.
            var kept = content == null || !direction.equals("YOU_OWE")
                    || commitment.kind() != KnowledgeChange.CommitmentKind.PROMISE ? null
                    : debts.contains(commitment.commitmentId()) ? TypedCommand.Promise.Kept.DEBT : Promises.kept(commitment.creditorId(),
                            commitment.subjectRef(), commitment.fromWorldTime() != null, content.quests().quests().keySet());
            promises.add(new Promise(commitment.commitmentId(), commitment.kind().name(), direction,
                    names.get(commitment.debtorId()), names.get(commitment.creditorId()), commitment.terms(),
                    commitment.termsLocale(), commitment.fromWorldTime(), commitment.dueWorldTime(), commitment.overdue(),
                    commitment.madeRevision(),
                    kept == null ? null : kept.wire(), kept == TypedCommand.Promise.Kept.QUEST
                            ? Promises.questId(commitment.subjectRef()) : null));
        }
        promises.sort(Comparator.comparingLong(Promise::madeRevision).reversed().thenComparing(Promise::commitmentId));
        return new Knowledge(found.size(), List.copyOf(found.subList(0, Math.min(found.size(), MAX_KNOWLEDGE))),
                promises.size(), List.copyOf(promises.subList(0, Math.min(promises.size(), MAX_KNOWLEDGE))));
    }

    /** One page of the public event history, newest first, as {@link Chronicle} tells it. */
    private Journal journal(Chronicle.Teller teller, Long before, int limit) {
        var part = chronicle.read(teller, before, limit, Chronicle.Only.ALL, line -> true);
        return new Journal(part.lines().stream().map(line -> new Entry(line.sequence(), line.type(), line.revision(),
                Clock.at(line.seconds()), line.statement())).toList(), part.nextBefore());
    }

    /** @return the public name of a definition, or null without content or text */
    private static Text definitionName(PanelContent content, SupportedLocale locale, String definition) {
        return content == null ? null : content.name(locale, definition).orElse(null);
    }

    /** @return the public name of a rule entry, or null without content or text */
    private static Text name(PanelContent content, SupportedLocale locale, String group, String id) {
        return content == null ? null : content.nested(locale, group, id).orElse(null);
    }

    /** Decode a stored integer allocation; malformed stored content fails closed. */
    private Map<String, Integer> numbers(String value) {
        return json.readValue(value, NUMBERS);
    }

    /** Fail rather than present a silently incomplete list. */
    private static <T> List<T> bounded(List<T> rows) {
        if (rows.size() > MAX_ROWS) {
            throw new IllegalStateException("panel limit exceeded");
        }
        return List.copyOf(rows);
    }

    /** Public identity and revision tokens; a client discards replies for a scope it no longer shows. */
    public record Scope(UUID adventureId, UUID campaignId, UUID contentRevisionId, long stateRevision) { }

    /**
     * A resolved public text with its actual language.
     *
     * @param text the text
     * @param locale language of the text
     * @param fallback true when the requested language had no overlay and the source language is shown
     */
    public record Text(String text, String locale, boolean fallback) { }

    /**
     * The in-world clock position (docs/10 section 7): total seconds and the calendar reading of
     * {@link WorldClock}. It moves only when a command commits.
     */
    public record Clock(long seconds, long day, int hour, int minute, int second) {
        private static Clock of(WorldClock.Reading reading) {
            return new Clock(reading.seconds(), reading.day(), reading.hour(), reading.minute(), reading.second());
        }

        /** Read a moment of the world clock. */
        static Clock at(long seconds) {
            return of(WorldClock.read(seconds));
        }
    }

    /**
     * What the adventure's calendar calls the current moment (P22.10).
     *
     * @param part the part of the day
     * @param weekday the day of the week, or null when the calendar has no week
     * @param date the date, or null when the calendar has no months
     */
    public record Calendar(Text part, Text weekday, Date date) {
        /** Read a moment in the words of a calendar. */
        static Calendar of(WorldCalendar calendar, long seconds, SupportedLocale locale) {
            var weekday = calendar.weekday(seconds);
            var date = calendar.date(seconds);
            return new Calendar(text(calendar.part(seconds).name(), locale), weekday == null ? null : text(weekday.name(), locale),
                    date == null ? null : new Date(date.day(), text(date.month().name(), locale), date.year()));
        }

        private static Text text(WorldCalendar.Name name, SupportedLocale locale) {
            var word = name.in(locale.tag());
            return new Text(word.text(), word.locale(), !word.locale().equals(locale.tag()));
        }

        /** @return the moment in the adventure's own words, such as {@code Market Day, dusk, 3 Harvestmoon 412} */
        public String words() {
            return (weekday == null ? "" : weekday.text() + ", ") + part.text() + (date == null ? "" : ", " + date.day() + " "
                    + date.month().text() + (date.year() == null ? "" : " " + date.year()));
        }
    }

    /**
     * A date of the adventure's calendar.
     *
     * @param day day of the month, from 1
     * @param month name of the month
     * @param year the year, or null when the calendar counts none
     */
    public record Date(int day, Text month, Integer year) { }

    /**
     * What is coming (P22.10-B): what the calendar announces beforehand, and what the player's character has promised by a time.
     *
     * @param events the next dated events everybody knows of, at most {@value #MAX_AHEAD}
     * @param deadlines the next promises the engine breaks once their time is over, at most {@value #MAX_DEADLINES}
     */
    public record Coming(List<Ahead> events, List<Deadline> deadlines) {
        /**
         * Choose what a player is shown.
         *
         * @param content pinned content, or null when it cannot be loaded: no event is then known and nothing says what keeps a promise
         * @param now world time
         * @param promises the promises the panels show
         * @param locale narrative language
         * @return both lists, the next entry first, or null when nothing is coming
         */
        static Coming of(PanelContent content, long now, List<Promise> promises, SupportedLocale locale) {
            var calendar = content == null ? null : content.calendar();
            var events = calendar == null ? List.<Ahead>of() : calendar.ahead(now).stream().limit(MAX_AHEAD)
                    .map(event -> new Ahead(event.id(), Calendar.text(event.name(), locale), event.place() == null ? null
                            : new Place(event.place(), definitionName(content, locale, event.place())), Clock.at(event.at()),
                            Calendar.of(calendar, event.at(), locale))).toList();
            var deadlines = promises.stream().filter(promise -> promise.keptBy() != null && promise.dueWorldTime() != null
                    && promise.dueWorldTime() >= now).sorted(Comparator.comparing(Coming::next)).limit(MAX_DEADLINES)
                    .map(promise -> new Deadline(promise.commitmentId(), promise.creditor(), promise.terms(), promise.termsLocale(),
                            promise.fromWorldTime() == null ? null : Clock.at(promise.fromWorldTime()), Clock.at(promise.dueWorldTime()),
                            calendar == null ? null : Calendar.of(calendar, next(promise), locale))).toList();
            return events.isEmpty() && deadlines.isEmpty() ? null : new Coming(events, deadlines);
        }

        /** When a promise asks for the player: a meeting when it begins, any other when its time is over. */
        private static long next(Promise promise) {
            return promise.fromWorldTime() == null ? promise.dueWorldTime() : promise.fromWorldTime();
        }
    }

    /**
     * A dated event that has not happened yet.
     *
     * @param place where it happens, or null
     * @param clock when it happens
     * @param calendar that moment in the adventure's words
     */
    public record Ahead(String eventId, Text name, Place place, Clock clock, Calendar calendar) { }

    /**
     * A promise of the player's character that can no longer be kept when its time has passed.
     *
     * @param creditor what the player calls whoever was promised, or null
     * @param starts when a meeting begins (P22.10-D), or null for any other promise
     * @param clock the last moment it can be kept
     * @param calendar {@code starts}, or else {@code clock}, in the adventure's words; null when it has none
     */
    public record Deadline(UUID commitmentId, String creditor, String terms, String termsLocale, Clock starts, Clock clock,
            Calendar calendar) { }

    /** A location by canonical identity with its public name when the pack has one. */
    public record Place(String id, Text name) { }

    /** An attribute with its stored base value and the effective value after active conditions. */
    public record Stat(String key, Text name, long base, long effective) { }

    /** A trained skill rank. */
    public record Skill(String key, Text name, int rank) { }

    /** A statistic derived from attributes and skills by the pinned rules; recomputed, never stored. */
    public record Derived(String key, long value) { }

    /** The creation-bound player character. */
    public record Character(UUID actorId, String name, String role, Place location, List<Stat> attributes,
            List<Skill> skills, List<Derived> derived) { }

    /** Exact owned resource values and inclusive bounds. */
    public record Resource(String key, Text name, long minimum, long current, long maximum) { }

    /** An active condition with its stacks and the rounds it still lasts. */
    public record Condition(String id, Text name, int stacks, int remainingRounds) { }

    /** A learned ability and rank; this does not claim the ability is usable right now. */
    public record Ability(String id, Text name, int rank) { }

    /** An owned item stack; {@code wornIn} is the slot when this instance is equipped, otherwise null. */
    public record Item(UUID itemId, String definitionId, Text name, int quantity, String rarity, Text rarityName,
            String wornIn) { }

    /** One worn item instance with the hands it occupies. */
    public record Worn(UUID itemId, String definitionId, Text name, String slot, int hands) { }

    /**
     * An objective of a started quest.
     *
     * @param satisfied whether the engine has recorded it as satisfied
     * @param answer what the character found out, for one that asks a question and is met, or null (P22.12-C)
     */
    public record Objective(String id, Text description, boolean optional, boolean satisfied, Text answer) { }

    /** Item units an ending settled, as the pinned outcome declares them. */
    public record Reward(String itemId, Text name, int quantity) { }

    /** How an ended quest ended: the outcome, its kind (success, failure, alternative) and what it paid. */
    public record Outcome(String id, String kind, Text description, List<Reward> rewards) { }

    /** A discovered quest; objectives are listed once it has been accepted, the outcome once it has ended. */
    public record Quest(String id, Text name, Text summary, String status, long updatedRevision,
            List<Objective> objectives, Outcome outcome) { }

    /**
     * A known statement with the stance the player holds toward it, never whether it is true.
     *
     * @param acquisition how the player learned it, or null for common knowledge
     * @param informant what the player calls whoever told it, or null when nobody did
     * @param learnedWorldTime when the player learned it, or 0 for common knowledge
     */
    public record Discovery(UUID claimId, String stance, String acquisition, String informant, String statement,
            String statementLocale, long learnedRevision, long learnedWorldTime) { }

    /**
     * An open promise, obligation or agreement the player is party to or that is common knowledge.
     *
     * @param fromWorldTime when a meeting begins (P22.10-D), or null for any other entry
     * @param keptBy what keeps a promise the player owes (P22.5-C): {@code word}, {@code return}, {@code quest}, {@code meeting} or
     *        {@code debt} (P22.12-D2); null for every other entry and while the pinned content is unavailable
     * @param questId the quest that keeps it, or null
     */
    public record Promise(UUID commitmentId, String kind, String direction, String debtor, String creditor,
            String terms, String termsLocale, Long fromWorldTime, Long dueWorldTime, boolean overdue, long madeRevision,
            String keptBy, String questId) { }

    /** Typed knowledge, newest first; the totals count entries beyond the listed cap too. */
    public record Knowledge(int discoveriesTotal, List<Discovery> discoveries, int promisesTotal, List<Promise> promises) {
        /** No knowledge. */
        static final Knowledge EMPTY = new Knowledge(0, List.of(), 0, List.of());
    }

    /**
     * The bond between the player's character and somebody, as of the last time the two dealt with each other (P22.7-C).
     *
     * @param name what the player calls the person
     * @param companion whether the person travels along now
     * @param stage the author's name for what the bond has become, or null while no stage has begun
     * @param strained whether something stands between the two since that stage
     * @param romance {@code interested}, {@code courting}, {@code together}, {@code committed}, {@code ended} by the player or {@code left}
     *        by the person; null for nothing and while the player has romance turned off (P22.7-D)
     * @param reasons what changed it lately, newest first
     * @param tastes what the person was seen to think of a gift
     */
    public record Bond(UUID actorId, String name, boolean companion, Text stage, boolean strained, String romance,
            List<BondReason> reasons, List<Taste> tastes) { }

    /**
     * Something that changed a bond, in kind and never as an amount.
     *
     * @param cause {@code spoken-to}, {@code gift}, {@code trade}, {@code promise-kept}, {@code promise-broken}, {@code quest-ended},
     *        {@code encounter-ended} or {@code deed}
     * @param effect {@code better}, {@code worse} or {@code mixed}
     * @param questId the quest that ended, or null
     * @param clock when something like it last did
     */
    public record BondReason(String cause, String effect, String questId, Text questName, Clock clock) { }

    /** How the person takes an item: {@code loved}, {@code liked}, {@code disliked} or {@code refuses}. */
    public record Taste(String itemId, Text name, String taste) { }

    /** One worded public event with the in-world time it happened. */
    public record Entry(long sequence, String type, long stateRevision, Clock clock, String statement) { }

    /** One page of the event history, newest first; {@code nextBefore} is the cursor for the next older page. */
    public record Journal(List<Entry> entries, Long nextBefore) { }

    /**
     * What the player has reached and can buy (P13.6-F).
     *
     * @param level level reached, 1 or more
     * @param maxLevel highest level of the content, or null for none
     * @param experience cumulative experience
     * @param levelStart experience that reached this level
     * @param nextLevel experience that reaches the next one, or null at the highest level
     * @param trainingPoints unspent points for skills and abilities
     * @param attributePoints unspent points for attributes
     * @param choices every attribute, skill and ability that can still grow, in this order and by identity inside each group
     */
    public record Growth(int level, Integer maxLevel, long experience, long levelStart, Long nextLevel, int trainingPoints,
            int attributePoints, List<Choice> choices) { }

    /**
     * One purchase as the engine would decide it now, outside a fight.
     *
     * @param kind {@code attribute}, {@code skill} or {@code ability}
     * @param id key or canonical ID, as {@code ADVANCE_CHARACTER} takes it
     * @param name public name, or null
     * @param from stored value or rank; 0 for an ability
     * @param to the value one purchase leads to, also when it is refused
     * @param trainingCost training points it costs, also when it is refused
     * @param attributeCost attribute points likewise
     * @param refusal name of the {@link org.rpgengine.progression.Advancement.Refusal}, or null when it can be bought
     * @param needs prerequisites of an ability; empty for the other kinds
     */
    public record Choice(String kind, String id, Text name, int from, int to, int trainingCost, int attributeCost,
            String refusal, List<Need> needs) { }

    /** A prerequisite of an ability: a {@code skill} at a rank, or an {@code ability} (rank 1), and whether it is met. */
    public record Need(String kind, String id, Text name, int rank, boolean met) { }

    /**
     * Items a defeated opponent left at the player's location, claimed whole with {@code CLAIM_LOOT}.
     *
     * @param holder public name of the opponent that carried them, or null
     */
    public record Lot(UUID encounterId, String lotId, Text holder, String definitionId, Text name, int quantity) { }

    /**
     * Complete detached panels at one committed revision.
     *
     * @param scope identity and revision tokens
     * @param locale narrative language the event statements are worded in
     * @param contentAvailable false when the pinned content could not be loaded (no names, no quests)
     * @param clock current world time
     * @param character the player character, or null for a legacy campaign without one
     * @param bonds bonds there is something to tell about, companions first; empty for a campaign without relationship rules
     * @param advancement levels, points and choices; null, and then absent from the reply, without a growth profile
     * @param loot lots the player could claim here now, empty during a fight; null, and then absent, when no opponent of the
     *     content carries anything
     * @param calendar the moment in the words of the adventure's calendar; null, and then absent, when it declares none (P22.10)
     * @param coming what is coming; null, and then absent, when nothing is (P22.10-B)
     */
    public record Panels(Scope scope, String locale, boolean contentAvailable, Clock clock, Character character,
            List<Resource> resources, List<Condition> conditions, List<Ability> abilities,
            List<Item> inventory, List<Worn> equipment, List<Quest> quests, Knowledge knowledge, List<Bond> bonds,
            Journal journal, @JsonInclude(JsonInclude.Include.NON_NULL) Growth advancement,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Lot> loot,
            @JsonInclude(JsonInclude.Include.NON_NULL) Calendar calendar,
            @JsonInclude(JsonInclude.Include.NON_NULL) Coming coming) {
        /** With nothing coming, the shape used before P22.10-B. */
        public Panels(Scope scope, String locale, boolean contentAvailable, Clock clock, Character character,
                List<Resource> resources, List<Condition> conditions, List<Ability> abilities, List<Item> inventory,
                List<Worn> equipment, List<Quest> quests, Knowledge knowledge, List<Bond> bonds, Journal journal, Growth advancement,
                List<Lot> loot, Calendar calendar) {
            this(scope, locale, contentAvailable, clock, character, resources, conditions, abilities, inventory, equipment, quests,
                    knowledge, bonds, journal, advancement, loot, calendar, null);
        }

        /** Without a calendar, the shape used before P22.10. */
        public Panels(Scope scope, String locale, boolean contentAvailable, Clock clock, Character character,
                List<Resource> resources, List<Condition> conditions, List<Ability> abilities, List<Item> inventory,
                List<Worn> equipment, List<Quest> quests, Knowledge knowledge, List<Bond> bonds, Journal journal, Growth advancement,
                List<Lot> loot) {
            this(scope, locale, contentAvailable, clock, character, resources, conditions, abilities, inventory, equipment, quests,
                    knowledge, bonds, journal, advancement, loot, null);
        }
    }

    /** Uniform missing, foreign or mismatched scope signal; retains no identities or diagnostics. */
    public static final class ScopeUnavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** Construct a fixed failure without scope input. */
        public ScopeUnavailable() {
            super("campaign scope unavailable");
        }
    }
}
