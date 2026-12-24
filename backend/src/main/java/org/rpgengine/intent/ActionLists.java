package org.rpgengine.intent;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.ExplorationOptions;
import org.rpgengine.commands.OperationAdmissionFailure;
import org.rpgengine.memory.PackGlossaries;
import org.springframework.stereotype.Service;

/**
 * The public list of what the player can do now (P08.8-B): {@link ExplorationOptions} with display names in the campaign's
 * language. It adds no rule of its own, so it lists exactly what the admission rules answered.
 *
 * <p>A name is shown only when the pinned pack's text is public ({@link PackGlossaries#name}); otherwise the option has a
 * null name and the page falls back to its identifier. That covers every definition of a dependency pack.
 */
@Service
public class ActionLists {
    private final CommandRuleCatalogs catalogs;
    private final ActionReader reader;
    private final PackGlossaries names;

    /**
     * @param catalogs pinned rule catalogs
     * @param reader snapshot of the options
     * @param names public display names of the pinned pack
     */
    public ActionLists(CommandRuleCatalogs catalogs, ActionReader reader, PackGlossaries names) {
        this.catalogs = Objects.requireNonNull(catalogs, "catalogs");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.names = Objects.requireNonNull(names, "names");
    }

    /** The state the listing describes. */
    public record Scope(UUID adventureId, UUID campaignId, UUID contentRevisionId, long stateRevision) { }

    /** An actor by identity and the name the player sees. */
    public record Person(UUID actorId, String name) { }

    /**
     * A place one move reaches.
     *
     * @param destinationId canonical location ID
     * @param name public name, or null
     * @param travelSeconds in-world seconds the move takes; zero for an instantaneous link
     */
    public record Destination(String destinationId, PackGlossaries.LocalizedName name, long travelSeconds) { }

    /** One cost of an ability, in units of a resource of the ability's own pack. */
    public record Cost(String resourceKey, int amount) { }

    /**
     * A learned ability.
     *
     * @param abilityId canonical ability ID
     * @param name public name, or null
     * @param targetPolicy {@code self}, {@code single}, {@code multiple} or {@code area}
     * @param maxTargets most explicit targets of a {@code multiple} ability
     * @param costs costs by resource key order
     * @param blocked the {@code COMMAND_*} code a use would be refused with now, or null
     */
    public record Ability(String abilityId, PackGlossaries.LocalizedName name, String targetPolicy, int maxTargets,
            List<Cost> costs, String blocked) { }

    /** The longest wait that is legal now, in in-world seconds. */
    public record Wait(long maxSeconds) { }

    /**
     * What the player can do.
     *
     * @param scope the state described
     * @param locale the campaign's language tag
     * @param available whether the player may act in exploration now
     * @param reason why not, as a {@code COMMAND_*} code; null when available
     * @param interpretation whether typed words can be interpreted: {@code enabled}, {@code disabled} by the owner, or
     *        {@code unavailable} because no runtime takes work
     * @param self the acting player, or null when not available
     * @param destinations reachable places
     * @param people perceived actors at the player's location
     * @param abilities learned abilities
     * @param waiting the wait limit, or null when no time can pass or nothing is available; the wire calls it {@code wait}, a name
     *        that Java forbids for a record component
     */
    public record Listing(Scope scope, String locale, boolean available, String reason, String interpretation, Person self,
            List<Destination> destinations, List<Person> people, List<Ability> abilities, @JsonProperty("wait") Wait waiting) { }

    /**
     * List the options of one owned campaign.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param interpretation interpretation capability to report
     * @return the listing, also when nothing is available
     * @throws org.rpgengine.panels.PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Listing read(UUID owner, UUID adventure, UUID campaign, String interpretation) {
        Objects.requireNonNull(interpretation, "interpretation");
        // Content and names load in transactions of their own; the pinned revision never changes, so both match the snapshot.
        var snapshot = reader.read(owner, adventure, campaign, catalogs.pinned(owner, adventure, campaign));
        var head = snapshot.head();
        var scope = new Scope(adventure, campaign, head.contentRevisionId(), head.stateRevision());
        String locale = head.locale().tag();
        var options = snapshot.reading().options();
        if (options == null) {
            return new Listing(scope, locale, false, snapshot.reading().unavailable().code(), interpretation, null, List.of(),
                    List.of(), List.of(), null);
        }
        return new Listing(scope, locale, true, null, interpretation, person(options.self()),
                options.destinations().stream().map(place -> new Destination(place.destinationId(),
                        name(adventure, head, place.destinationId()), place.travelSeconds())).toList(),
                options.people().stream().map(ActionLists::person).toList(),
                options.abilities().stream().map(ability -> new Ability(ability.abilityId(),
                        name(adventure, head, ability.abilityId()), ability.targetPolicy(), ability.maxTargets(),
                        ability.costs().stream().map(cost -> new Cost(cost.resourceKey(), cost.amount())).toList(),
                        code(ability.blocked()))).toList(),
                options.maxWaitSeconds() > 0 ? new Wait(options.maxWaitSeconds()) : null);
    }

    /** The public name in the campaign's language, or null. */
    private PackGlossaries.LocalizedName name(UUID adventure, ActionReader.Head head, String definition) {
        return names.name(adventure, head.contentRevisionId(), head.locale(), definition).orElse(null);
    }

    /** Copy an actor's identity and name. */
    private static Person person(ExplorationOptions.Person person) {
        return new Person(person.actorId(), person.name());
    }

    /** The public code of a refusal, or null without one. */
    private static String code(OperationAdmissionFailure.Kind refusal) {
        return refusal == null ? null : refusal.code();
    }
}
