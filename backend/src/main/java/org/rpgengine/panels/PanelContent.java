package org.rpgengine.panels;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.rpgengine.characters.CharacterRuleCatalog;
import org.rpgengine.content.CampaignCalendar;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.Definition;
import org.rpgengine.content.PackLocalization;
import org.rpgengine.narration.BondView;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.progression.ProgressionRules;
import org.rpgengine.quests.QuestRules;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.world.RelationshipRules;

/**
 * Detached view of one pinned pack closure for panels (P10.5): the quest rules and character rules
 * that decide what a panel may show, and the root pack's localized text. It is built once per sealed
 * revision by {@link PanelContents} and holds no canonical state.
 *
 * <p>Text is resolved only for root-pack definitions (dependency references are qualified with
 * {@code pack#} and have no overlay here) and only when the source text is public; a secret text, a
 * missing field and a qualified reference all read as absent, so the caller shows the stable
 * identifier instead of guessing.
 *
 * @param quests prose-free quest projection, including which quests are hidden background content
 * @param characters rarity, equipment and ability facts of items, skills and conditions
 * @param localization compiled text of the root pack
 * @param ruleOwners definition that owns a nested name: {@code attributes/might} maps to its rule ID
 * @param bonds relationship rules by canonical NPC definition ID, only to read what a stored bond means ({@link BondView})
 * @param places every location of the closure by canonical ID, secret ones included (P22.9)
 * @param terms text field of the name of each negotiation term, by {@code encounter/term}, for the root pack (P22.9)
 * @param disclosed canonical IDs of the people and factions of the closure that the pack does not keep secret (P22.9-B)
 * @param progression growth profiles and carried lots; {@link ProgressionRules#NONE} for content that declares neither
 * @param calendar what the closure calls the hour and the day (P22.10), or null when no pack of it declares a calendar
 */
record PanelContent(QuestRules quests, CharacterRuleCatalog characters, PackLocalization localization,
        Map<String, String> ruleOwners, Map<String, RelationshipRules> bonds, Map<String, Place> places, Map<String, String> terms,
        Set<String> disclosed, ProgressionRules progression, WorldCalendar calendar) {
    /** Nested groups of a rule definition whose entries carry a localized name. */
    private static final List<String> GROUPS = List.of("attributes", "resources", "tiers", "policies");

    /**
     * What the pack says of a location, apart from its texts.
     *
     * @param disclosed whether it is no secret
     * @param routes seconds each open way out of it takes, by the canonical ID of where it leads; a blocked one is left out, because
     *        the player is never told of it
     */
    record Place(boolean disclosed, Map<String, Long> routes) {
        /** Freeze the routes. */
        Place {
            routes = Map.copyOf(routes);
        }
    }

    /** Freeze the owner index and require every part. */
    PanelContent {
        Objects.requireNonNull(quests, "quests");
        Objects.requireNonNull(characters, "characters");
        Objects.requireNonNull(localization, "localization");
        ruleOwners = Map.copyOf(ruleOwners);
        bonds = Map.copyOf(bonds);
        places = Map.copyOf(places);
        terms = Map.copyOf(terms);
        disclosed = Set.copyOf(disclosed);
        Objects.requireNonNull(progression, "progression");
    }

    /**
     * Derive the panel view of a sealed, recompiled closure.
     *
     * @param snapshot privileged compiled closure; it is not retained
     * @return the content
     * @throws IllegalArgumentException when the closure breaks a shape the compiler guarantees
     */
    static PanelContent from(CampaignPackSnapshot snapshot) {
        CompiledPack root = snapshot.root();
        var owners = new LinkedHashMap<String, String>();
        for (Definition definition : root.definitions()) {
            if (!definition.kind().equals("rule")) {
                continue;
            }
            for (String group : GROUPS) {
                for (Map<?, ?> entry : children(definition.data().get(group))) {
                    if (entry.get("id") instanceof String id) {
                        owners.putIfAbsent(group + "/" + id, definition.id());
                    }
                }
            }
        }
        return new PanelContent(QuestRules.from(snapshot), CharacterRuleCatalog.from(snapshot), root.localization(), owners,
                BondView.rules(snapshot), places(snapshot), terms(root), disclosed(snapshot), ProgressionRules.from(snapshot),
                CampaignCalendar.declared(snapshot) ? CampaignCalendar.of(snapshot) : null);
    }

    /** The people and factions of the closure that are no secret. */
    private static Set<String> disclosed(CampaignPackSnapshot snapshot) {
        var disclosed = new HashSet<String>();
        for (CompiledPack pack : snapshot.packs().values()) {
            for (Definition definition : pack.definitions()) {
                if ((definition.kind().equals("npc") || definition.kind().equals("faction"))
                        && !"secret".equals(definition.data().get("knowledge"))) {
                    disclosed.add(snapshot.resolve(pack, definition.id(), definition.kind()).id());
                }
            }
        }
        return disclosed;
    }

    /** Every location of the closure with its open ways out. */
    private static Map<String, Place> places(CampaignPackSnapshot snapshot) {
        var places = new HashMap<String, Place>();
        for (CompiledPack pack : snapshot.packs().values()) {
            for (Definition definition : pack.definitions()) {
                if (!definition.kind().equals("location")) {
                    continue;
                }
                var routes = new HashMap<String, Long>();
                for (Map<?, ?> link : children(definition.data().get("links"))) {
                    if (Boolean.TRUE.equals(link.get("accessible"))) {
                        routes.put(snapshot.resolve(pack, (String) link.get("to"), "location").id(),
                                link.get("minutes") instanceof Number minutes ? minutes.longValue() * 60 : 0L);
                    }
                }
                places.put(snapshot.resolve(pack, definition.id(), "location").id(),
                        new Place(!"secret".equals(definition.data().get("knowledge")), routes));
            }
        }
        return places;
    }

    /** Where the name of every negotiation term is; a term belongs to the action that offers it. */
    private static Map<String, String> terms(CompiledPack root) {
        var terms = new HashMap<String, String>();
        for (Definition definition : root.definitions()) {
            if (definition.kind().equals("encounter")) {
                for (Map<?, ?> action : children(definition.data().get("actions"))) {
                    for (String side : List.of("terms", "counteroffer")) {
                        if (action.get(side) instanceof Map<?, ?> declared) {
                            terms.put(definition.id() + "/" + declared.get("id"), "/actions/" + action.get("id") + "/" + side + "/name");
                        }
                    }
                }
            }
        }
        return terms;
    }

    /** The objects of an optional list. */
    private static List<Map<?, ?>> children(Object value) {
        var children = new ArrayList<Map<?, ?>>();
        if (value instanceof List<?> list) {
            for (Object child : list) {
                if (child instanceof Map<?, ?> entry) {
                    children.add(entry);
                }
            }
        }
        return children;
    }

    /**
     * Resolve the public name of a root-pack definition.
     *
     * @return the name, or empty for a qualified, unknown, secret or unnamed definition
     */
    Optional<PlayPanels.Text> name(SupportedLocale locale, String definition) {
        return text(locale, definition, "/name");
    }

    /**
     * Resolve the public name of an attribute, resource, rarity tier or rest declared inside a rule.
     *
     * @param group {@code attributes}, {@code resources}, {@code tiers} or {@code policies}
     * @param id the entry ID
     * @return the name, or empty when the entry has no public name
     */
    Optional<PlayPanels.Text> nested(SupportedLocale locale, String group, String id) {
        String owner = ruleOwners.get(group + "/" + id);
        return owner == null ? Optional.empty() : text(locale, owner, "/" + group + "/" + id + "/name");
    }

    /**
     * Resolve any public text field of a root-pack definition.
     *
     * @param locale requested language
     * @param definition root-pack definition ID
     * @param field text field pointer such as {@code /summary} or {@code /objectives/reach/description}
     * @return the text; empty when the reference is qualified, the field is missing, blank or not public
     */
    Optional<PlayPanels.Text> text(SupportedLocale locale, String definition, String field) {
        if (definition == null || definition.contains("#")) {
            return Optional.empty();
        }
        try {
            var resolved = localization.resolve(definition, field, locale.tag());
            String text = resolved.text().strip();
            if (!"public".equals(resolved.visibility()) || text.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new PlayPanels.Text(text, resolved.locale(), resolved.fallback()));
        } catch (IllegalArgumentException missing) {
            // A field the pack does not declare simply has no text.
            return Optional.empty();
        }
    }
}
