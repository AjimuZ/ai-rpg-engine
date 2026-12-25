package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.knowledge.KnowledgeLedger;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.world.LifeStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What becomes of the people of the world (P22.6-A, ADR 0080). The pack's author says when somebody is taken captive, goes away,
 * dies or comes back, and with which words that is told. A change is brought about by the player's command, after its quests, so its
 * cause is an event of that command; it happens once, and at most one happens to a person at a time.
 *
 * <p>Who is there sees it. Everybody else has to be told, because the status itself is shown to nobody: the words are a fact of the
 * pack ({@link TopicRules.Fact}), and until the change has happened no topic and no rumor can tell them ({@link #pending}).
 */
final class Lives {
    /** Most changes one command brings about; the others are still due with the next one. */
    static final int MAX_CHANGES = 16;

    /** Static rules only. */
    private Lives() { }

    /**
     * What can become of one NPC of the pinned content.
     *
     * @param home canonical ID of the place the definition gives it, where it comes back to when a change names no other
     * @param changes changes in the author's order, with unique IDs
     */
    record Rules(String home, List<Change> changes) {
        /** Require the place and freeze the list. */
        Rules {
            Objects.requireNonNull(home, "home");
            changes = List.copyOf(changes);
        }
    }

    /**
     * One change of a life.
     *
     * @param id identifier local to the NPC
     * @param to the new status
     * @param at canonical ID of the place of a captive or of somebody who comes back, or null
     * @param when condition over what the player did
     * @param fact what happened, in the author's words
     */
    record Change(String id, LifeStatus to, String at, QuestPredicate when, TopicRules.Fact fact) {
        /** Require every part except the place. */
        Change {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(when, "when");
            Objects.requireNonNull(fact, "fact");
        }
    }

    /**
     * Somebody whose life can still change, as a command finds them.
     *
     * @param id the actor
     * @param rowVersion storage version the commit must still observe
     * @param status status before the command
     * @param location place before the command, or null
     * @param open whether the player perceives this person when it is where they are
     * @param subjectRef what a claim about this person names
     * @param rules what the pinned content says
     * @param happened IDs of the changes that already happened
     */
    record Person(UUID id, long rowVersion, LifeStatus status, String location, boolean open, String subjectRef, Rules rules,
            Set<String> happened) {
        /** Require the identity and freeze the set. */
        Person {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(status, "status");
            KnowledgeRefs.require(subjectRef, "subjectRef");
            Objects.requireNonNull(rules, "rules");
            happened = Set.copyOf(happened);
        }

        /**
         * @param world what the player did, the command included
         * @return the first change in the author's order that is due and changes the status, or null
         */
        Change next(QuestPredicate.Facts world) {
            return status == LifeStatus.DEAD ? null : rules.changes().stream()
                    .filter(change -> change.to() != status && !happened.contains(change.id()) && change.when().test(world))
                    .findFirst().orElse(null);
        }

        /** @return where that change leaves the person: nowhere, at its own place, where the person is, or at home */
        String after(Change change) {
            return !change.to().placed() ? null : change.at() != null ? change.at() : location != null ? location : rules.home();
        }
    }

    /**
     * One resolved change, for the commit.
     *
     * @param actorId whose life
     * @param rowVersion storage version the commit must still observe
     * @param changeId the change of the pinned content
     * @param before status before
     * @param after status after
     * @param location place after, or null
     * @param factRef reference of the fact that tells it
     * @param eventIndex index in the plan of the event that announces it
     */
    record Turn(UUID actorId, long rowVersion, String changeId, LifeStatus before, LifeStatus after, String location, String factRef,
            int eventIndex) {
        /** Require a change that moves the status and says where the person is exactly when it is somewhere. */
        Turn {
            Objects.requireNonNull(actorId, "actorId");
            Objects.requireNonNull(changeId, "changeId");
            Objects.requireNonNull(factRef, "factRef");
            if (before == after || before == LifeStatus.DEAD || after.placed() != (location != null) || eventIndex < 0) {
                throw new IllegalArgumentException("not a change of a life");
            }
        }
    }

    /**
     * Read the validated life of one NPC.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares the NPC
     * @param npc local definition ID
     * @param data its data
     * @return its changes, or null when nothing can become of it
     */
    static Rules compile(CampaignPackSnapshot snapshot, CompiledPack pack, String npc, Map<?, ?> data) {
        if (!(data.get("life") instanceof Map<?, ?> life) || !(life.get("changes") instanceof List<?> declared) || declared.isEmpty()) {
            return null;
        }
        return new Rules(snapshot.resolve(pack, (String) data.get("location"), "location").id(),
                declared.stream().map(entry -> (Map<?, ?>) entry).map(change -> new Change((String) change.get("id"),
                        LifeStatus.of((String) change.get("to")), change.get("at") instanceof String place
                                ? snapshot.resolve(pack, place, "location").id() : null,
                        QuestPredicate.compile(change.get("when"), snapshot, pack),
                        TopicRules.fact(snapshot, pack, npc, false, (String) change.get("fact")))).toList());
    }

    /**
     * Read everybody whose life can still change.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @param catalog pinned rules
     * @return the people in identity order; none when the content changes no life
     */
    static List<Person> people(JdbcTemplate jdbc, UUID campaign, UUID player, CommandRuleCatalog catalog) {
        if (catalog.lives().isEmpty()) {
            return List.of();
        }
        var happened = new HashMap<UUID, Set<String>>();
        jdbc.query("select actor_id, change_id from actor_life_change where campaign_id = ?", row -> {
            happened.computeIfAbsent(row.getObject(1, UUID.class), actor -> new HashSet<>()).add(row.getString(2));
        }, campaign);
        record Row(UUID id, String definition, long version, LifeStatus status, String location) { }
        var rows = jdbc.query("select id, definition_id, row_version, life_status, location_id from actor where campaign_id = ? and "
                + "kind = 'NPC' and life_status <> 'DEAD' and definition_id = any(cast(? as text[])) order by id",
                (row, index) -> new Row(row.getObject(1, UUID.class), row.getString(2), row.getLong(3),
                        LifeStatus.valueOf(row.getString(4)), row.getString(5)), campaign,
                catalog.lives().keySet().toArray(new String[0]));
        var people = new ArrayList<Person>();
        for (Row row : rows) {
            var rules = catalog.lives().get(row.definition());
            var past = happened.getOrDefault(row.id(), Set.of());
            if (rules.changes().stream().anyMatch(change -> !past.contains(change.id()))) {
                people.add(new Person(row.id(), row.version(), row.status(), row.location(),
                        Boolean.TRUE.equals(catalog.actorDefinitions().get(row.definition()))
                                || KnowledgeLedger.revealedTo(jdbc, campaign, player, KnowledgeRefs.actor(row.id())),
                        Lessons.subject(jdbc, campaign, rules.changes().getFirst().fact(), catalog), rules, past));
            }
        }
        return List.copyOf(people);
    }

    /**
     * What has not happened yet, so nobody can tell it.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign scope
     * @param catalog pinned rules
     * @return references of the facts of every change still to come
     */
    static Set<String> pending(JdbcTemplate jdbc, UUID campaign, CommandRuleCatalog catalog) {
        if (catalog.lives().isEmpty()) {
            return Set.of();
        }
        var pending = new HashSet<String>();
        catalog.lives().values().forEach(rules -> rules.changes().forEach(change -> pending.add(change.fact().ref())));
        jdbc.queryForList("select fact_ref from actor_life_change where campaign_id = ?", String.class, campaign)
                .forEach(pending::remove);
        return pending;
    }

    /**
     * Store the changes one command brought about. A captive or somebody who comes back is placed here; their routine, when they have
     * one, applies right after.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction, after the operation's events
     * @param campaign campaign whose row the caller has locked
     * @param turns the resolved changes
     * @param catalog pinned rules, which must declare each of them
     * @param at provenance of the committing operation
     * @return the query scopes written
     * @throws IllegalStateException for a change the content does not declare, or a person who changed since the plan was made
     */
    static Set<String> applyWithin(JdbcTemplate jdbc, UUID campaign, List<Turn> turns, CommandRuleCatalog catalog,
            KnowledgeLedger.Provenance at) {
        var scopes = new LinkedHashSet<String>();
        for (Turn turn : turns) {
            var definition = jdbc.queryForList("select definition_id from actor where campaign_id = ? and id = ? and definition_id is "
                    + "not null", String.class, campaign, turn.actorId());
            var rules = definition.isEmpty() ? null : catalog.lives().get(definition.getFirst());
            if (rules == null || rules.changes().stream().noneMatch(change -> change.id().equals(turn.changeId())
                    && change.to() == turn.after() && change.fact().ref().equals(turn.factRef()))) {
                throw new IllegalStateException("the pinned content declares no such change of a life");
            }
            // The row that says why comes first: the database refuses a status without it.
            jdbc.update("insert into actor_life_change (campaign_id, actor_id, change_id, status_before, status_after, fact_ref, "
                    + "changed_revision, changed_world_time, event_sequence) values (?, ?, ?, ?, ?, ?, ?, ?, ?)", campaign,
                    turn.actorId(), turn.changeId(), turn.before().name(), turn.after().name(), turn.factRef(), at.revision(),
                    at.worldTime(), at.firstSequence() + turn.eventIndex());
            if (jdbc.update("update actor set life_status = ?, location_id = ?, row_version = row_version + 1 where campaign_id = ? "
                    + "and id = ? and row_version = ? and life_status = ?", turn.after().name(), turn.location(), campaign,
                    turn.actorId(), turn.rowVersion(), turn.before().name()) != 1) {
                throw new IllegalStateException("somebody changed while the plan was made");
            }
            scopes.add("actor:" + turn.actorId());
        }
        return scopes;
    }
}
