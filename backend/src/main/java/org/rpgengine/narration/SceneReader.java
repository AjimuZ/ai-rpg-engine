package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.knowledge.KnowledgeLedger;
import org.rpgengine.narration.SceneCard.Authored;
import org.rpgengine.narration.SceneCard.Bond;
import org.rpgengine.narration.SceneCard.Person;
import org.rpgengine.narration.SceneCard.Promise;
import org.rpgengine.narration.SceneCard.Scene;
import org.rpgengine.narration.SceneCard.Standing;
import org.rpgengine.narration.SceneCard.Text;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestStatus;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Reads the scene around the player inside the caller's snapshot (P22.2, ADR 0073), limited to what the player may know:
 * <ul>
 *   <li>a person is present only when the player's character perceived them in the commit being narrated. The commit wrote that
 *       observation with the rule that admits speech, so somebody concealed, gone or only reported by others is absent;</li>
 *   <li>a promise is one the player is party to, with a person present, and still open;</li>
 *   <li>a bond is one with a person present, as {@link BondView} lets the player know it (P22.7-C);</li>
 *   <li>a quest is active, not secret, has an objective still open and a public title;</li>
 *   <li>an authored moment is the one that waits for the player, or the one this commit told or let the player decide (P22.11-B). A choice
 *       that depends on a condition is not named;</li>
 *   <li>every authored text is public text of the pinned pack, read through {@link SceneTexts}.</li>
 * </ul>
 * Beliefs, other people's promises, real positions, goals and authored facts are not read. Nothing is written.
 */
final class SceneReader {
    /** Active quests examined for a title and an open objective. */
    private static final int MAX_QUEST_ROWS = 200;
    /** Conditions examined for a public name. */
    private static final int MAX_CONDITION_ROWS = 64;

    private final JdbcTemplate jdbc;

    /** @param jdbc JDBC access joined to the caller's snapshot */
    SceneReader(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * What the caller already read about the narrated moment.
     *
     * @param campaign authorized campaign
     * @param player the player's character
     * @param playerName its name
     * @param revision revision being narrated, which must be the campaign's current one
     * @param worldSeconds world time at that revision
     * @param locale language of the narration
     */
    record Moment(UUID campaign, UUID player, String playerName, long revision, long worldSeconds, SupportedLocale locale) {
    }

    /**
     * Read the scene.
     *
     * @param moment what is narrated
     * @param content texts of the pinned revision, or null when they cannot be loaded
     * @param involved people the narrated events name, who come first
     * @return the scene; its lists may be empty
     */
    Scene read(Moment moment, SceneTexts.Content content, Collection<UUID> involved) {
        SupportedLocale locale = moment.locale();
        String here = jdbc.query("select location_id from actor where campaign_id = ? and id = ?",
                (row, index) -> new String[] {row.getString(1)}, moment.campaign(), moment.player()).stream()
                .map(row -> row[0]).filter(Objects::nonNull).findFirst().orElse(null);
        List<Person> present = here == null ? List.of() : present(moment, here, content);
        List<Promise> promises = promises(moment, present);
        var first = new ArrayList<>(involved);
        promises.forEach(promise -> first.addAll(List.of(promise.debtorId(), promise.creditorId())));
        var people = new ArrayList<>(present);
        // A stable sort: people neither involved nor in a promise keep their order by name.
        people.sort(Comparator.comparingInt(person -> {
            int rank = first.indexOf(person.actorId());
            return rank < 0 ? Integer.MAX_VALUE : rank;
        }));
        return new Scene(locale, moment.playerName(), moment.worldSeconds(),
                content == null ? null : content.text(locale, here, "/name"),
                content == null ? null : content.text(locale, here, "/description"), people, promises,
                content == null ? List.of() : bonds(moment, content, people),
                content == null ? List.of() : quests(moment, content),
                content == null ? List.of() : conditions(moment, content),
                content == null ? WorldCalendar.STANDARD : content.calendar(), authored(moment, content));
    }

    /**
     * The last authored moment, while it waits for the player or when this very commit told it or ended it with a decision. The two events
     * are its only record, and like the engine this passes over a moment that the pinned content does not have.
     */
    private Authored authored(Moment moment, SceneTexts.Content content) {
        if (content != null && content.moments().isEmpty()) {
            return null;
        }
        record Latest(String id, String name, String locale, boolean asks, long began, Long ended, boolean chosen) { }
        var latest = jdbc.query("select b.payload ->> 'momentId', b.payload ->> 'name', b.payload ->> 'locale', b.payload ->> 'open' = "
                + "'true', b.state_revision, e.state_revision, e.payload ->> 'choice' is not null from campaign_event b left join "
                + "campaign_event e on e.campaign_id = b.campaign_id and e.sequence > b.sequence and e.event_type = 'MOMENT_ENDED' where "
                + "b.campaign_id = ? and b.event_type = 'MOMENT_BEGAN' order by b.state_revision desc limit 1",
                (row, index) -> new Latest(row.getString(1), row.getString(2), row.getString(3), row.getBoolean(4), row.getLong(5),
                        row.getObject(6, Long.class), row.getBoolean(7)), moment.campaign()).stream().findFirst().orElse(null);
        String name = latest == null ? null : SceneCard.line(latest.name());
        var staged = latest == null ? null : content == null ? SceneTexts.Staged.UNREAD : content.moments().get(latest.id());
        if (name == null || staged == null) {
            return null;
        }
        Standing standing = !latest.asks() ? latest.began() == moment.revision() ? Standing.TOLD : null
                : latest.ended() == null ? Standing.WAITS
                : latest.chosen() && latest.ended() == moment.revision() ? Standing.DECIDED : null;
        return standing == null ? null : new Authored(new Text(name, SupportedLocale.fromTag(latest.locale())), standing,
                standing != Standing.WAITS ? List.of() : staged.choices().stream().map(choice -> choice.get(moment.locale()))
                        .filter(Objects::nonNull).toList(), staged.brief().get(moment.locale()));
    }

    /** What is between the player and the people present, in their order; a bond with nothing to say yet is left out. */
    private List<Bond> bonds(Moment moment, SceneTexts.Content content, List<Person> people) {
        var standings = new HashMap<UUID, BondView.Standing>();
        BondView.of(jdbc, moment.campaign(), moment.player(), content.bonds(), people.stream().map(Person::actorId).toList())
                .forEach(standing -> standings.put(standing.person(), standing));
        var bonds = new ArrayList<Bond>();
        boolean reserved = standings.values().stream().anyMatch(standing -> standing.romance() != null)
                && Romances.settings(jdbc, moment.campaign()).reserved();
        for (Person person : people) {
            var standing = standings.get(person.actorId());
            String stage = standing == null || standing.stage() == null ? null : SceneCard.line(standing.stage().name());
            if (standing != null && (stage != null || standing.companion() || standing.romance() != null)) {
                bonds.add(new Bond(person.actorId(), person.name(), standing.companion(), stage == null ? null
                        : new Text(stage, SupportedLocale.fromTag(standing.stage().locale())), standing.strained(),
                        standing.romance(), reserved));
            }
        }
        return bonds;
    }

    /** Everyone the player perceived here in the narrated commit, sorted by what the player calls them. */
    private List<Person> present(Moment moment, String here, SceneTexts.Content content) {
        var present = new ArrayList<Person>();
        jdbc.query("select s.subject_actor_id, actor_name_for(?, a), a.definition_id, a.life_status = 'CAPTIVE' from actor_sighting "
                + "s join actor a on "
                + "a.campaign_id = s.campaign_id and a.id = s.subject_actor_id where s.campaign_id = ? and "
                + "s.observer_actor_id = ? and s.location_id = ? and s.acquisition = 'OBSERVED' and "
                + "s.observed_revision = ? and s.absence_revision is null order by 2, s.subject_actor_id limit ?",
                row -> {
                    String name = SceneCard.line(row.getString(2));
                    String definition = row.getString(3);
                    if (name != null) {
                        present.add(new Person(row.getObject(1, UUID.class), name,
                                content == null ? null : content.text(moment.locale(), definition, "/role"),
                                content == null ? null : content.text(moment.locale(), definition, "/description"),
                                content == null ? null : content.voice(moment.locale(), definition), row.getBoolean(4)));
                    }
                }, moment.player(), moment.campaign(), moment.player(), here, moment.revision(), KnowledgeLedger.MAX_OBSERVED);
        return present;
    }

    /**
     * Read the open promises between the player and somebody present: overdue ones first, then the newest.
     *
     * @param moment what is narrated
     * @param present the people whose promises count
     * @return at most {@value SceneCard#MAX_PROMISES} promises
     */
    List<Promise> promises(Moment moment, List<Person> present) {
        if (present.isEmpty()) {
            return List.of();
        }
        Map<UUID, String> names = new HashMap<>();
        present.forEach(person -> names.put(person.actorId(), person.name()));
        UUID[] others = names.keySet().toArray(new UUID[0]);
        names.put(moment.player(), moment.playerName());
        var promises = new ArrayList<Promise>();
        jdbc.query("select kind, debtor_actor_id, creditor_actor_id, terms, terms_locale, due_world_time from "
                + "actor_commitment where campaign_id = ? and status = 'OPEN' and ((debtor_actor_id = ? and "
                + "creditor_actor_id = any(?)) or (creditor_actor_id = ? and debtor_actor_id = any(?))) order by "
                + "coalesce(due_world_time < ?, false) desc, made_revision desc, id limit ?",
                row -> {
                    UUID debtor = row.getObject(2, UUID.class);
                    UUID creditor = row.getObject(3, UUID.class);
                    String terms = SceneCard.line(row.getString(4));
                    long due = row.getLong(6);
                    Long dueBy = row.wasNull() ? null : due;
                    if (terms != null) {
                        promises.add(new Promise(CommitmentKind.valueOf(row.getString(1)), debtor, names.get(debtor),
                                creditor, names.get(creditor), new Text(terms, SupportedLocale.fromTag(row.getString(5))),
                                dueBy));
                    }
                }, moment.campaign(), moment.player(), others, moment.player(), others, moment.worldSeconds(),
                SceneCard.MAX_PROMISES);
        return promises;
    }

    /** Titles of the public quests under way that still ask for something, the last changed first. */
    private List<Text> quests(Moment moment, SceneTexts.Content content) {
        var satisfied = new HashSet<List<String>>();
        jdbc.query("select quest_id, objective_id from quest_objective where campaign_id = ?",
                row -> {
                    satisfied.add(List.of(row.getString(1), row.getString(2)));
                }, moment.campaign());
        var titles = new ArrayList<Text>();
        for (String id : jdbc.queryForList("select quest_id from quest_state where campaign_id = ? and status = ? "
                + "order by updated_revision desc, quest_id limit ?", String.class, moment.campaign(),
                QuestStatus.ACTIVE.wire(), MAX_QUEST_ROWS)) {
            var rule = content.quests().quests().get(id);
            if (rule == null || rule.secret() || rule.objectives().stream()
                    .allMatch(objective -> satisfied.contains(List.of(id, objective.id())))) {
                continue;
            }
            Text title = content.text(moment.locale(), id, "/name");
            if (title != null && titles.size() < SceneCard.MAX_QUESTS) {
                titles.add(title);
            }
        }
        return titles;
    }

    /** Public names of the conditions on the player's character. */
    private List<Text> conditions(Moment moment, SceneTexts.Content content) {
        return jdbc.queryForList("select condition_id from actor_condition where campaign_id = ? and actor_id = ? "
                + "order by condition_id limit ?", String.class, moment.campaign(), moment.player(), MAX_CONDITION_ROWS)
                .stream().map(id -> content.text(moment.locale(), id, "/name")).filter(Objects::nonNull)
                .limit(SceneCard.MAX_CONDITIONS).toList();
    }
}
