package org.rpgengine.panels;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import org.rpgengine.combat.EncounterTemplate;
import org.rpgengine.narration.EventStatements;
import org.rpgengine.presentation.SupportedLocale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Words public events for the player with the names of things instead of their identities (P22.9, ADR 0087).
 *
 * <p>A stored event refers to places, items, quests, zones and opponents by identity. {@link EventStatements} words whatever stands in
 * the payload, so this class gives it a copy where each identity that has a public name in the pinned pack is replaced by that name.
 * The stored event is untouched. An identity without a public name, a secret one included, stays as it is, like everywhere else on the
 * page; so does an attack that is not an item, because packs give attacks no name.
 *
 * @param locale language of the sentences
 * @param content pinned content, or null when it cannot be loaded: everything then keeps its identity
 * @param hero display name of the player's character, or null for a campaign without one
 * @param fights template of each encounter the events refer to, by encounter identity
 */
record EventWording(SupportedLocale locale, PanelContent content, String hero, Map<String, String> fights) {
    /** How a settled fight ended, in words. */
    private static final Map<String, Map<SupportedLocale, String>> OUTCOMES = Map.of(
            "VICTORY", Map.of(SupportedLocale.EN, "victory", SupportedLocale.IT, "vittoria"),
            "DEFEAT", Map.of(SupportedLocale.EN, "defeat", SupportedLocale.IT, "sconfitta"),
            "ESCAPE", Map.of(SupportedLocale.EN, "escape", SupportedLocale.IT, "fuga"),
            "OBJECTIVE", Map.of(SupportedLocale.EN, "objective reached", SupportedLocale.IT, "obiettivo raggiunto"),
            "AGREEMENT", Map.of(SupportedLocale.EN, "agreement", SupportedLocale.IT, "accordo"),
            "PLAYER_SURRENDER", Map.of(SupportedLocale.EN, "surrender", SupportedLocale.IT, "resa"),
            "HOSTILE_SURRENDER", Map.of(SupportedLocale.EN, "surrender of the opposition", SupportedLocale.IT, "resa degli avversari"),
            "STALEMATE", Map.of(SupportedLocale.EN, "stalemate", SupportedLocale.IT, "stallo"));

    /** Freeze the fights. */
    EventWording {
        Objects.requireNonNull(locale, "locale");
        fights = Map.copyOf(fights);
    }

    /**
     * Word one event.
     *
     * @param type stored event type
     * @param version stored event version
     * @param payload stored event payload, which is not changed
     * @param names what the player calls the people the payload refers to
     * @return the sentence, or empty when {@link EventStatements} has none; names too long for a sentence give the one with identities
     */
    Optional<String> state(String type, int version, JsonNode payload, Map<UUID, String> names) {
        if (content != null && payload.isObject()) {
            var named = EventStatements.state(locale, type, version, named(type, (ObjectNode) payload.deepCopy()), names);
            if (named.isPresent()) {
                return named;
            }
        }
        return EventStatements.state(locale, type, version, payload, names);
    }

    /** Replace every identity that has a public name. */
    private ObjectNode named(String type, ObjectNode event) {
        String quest = event.path("questId").asString(null);
        if (quest != null) {
            replace(event, "objectiveId", id -> text(quest, "/objectives/" + id + "/description"));
            replace(event, "outcomeId", id -> text(quest, "/outcomes/" + id + "/description"));
        }
        for (String field : new String[] {"questId", "definitionId", "abilityId", "conditionId", "templateId",
                "placeId"}) {
            replace(event, field, this::definition);
        }
        replace(event, "resourceKey", id -> nested("resources", id));
        replace(event, "restId", id -> nested("policies", id));
        items(event.path("offered"));
        items(event.path("requested"));
        if (type.equals("CHARACTER_ADVANCED")) {
            // Its "id" is an attribute of the rules, or a skill or an ability of the pack (P13.6-D).
            replace(event, "id", event.path("kind").asString("").equals("ATTRIBUTE") ? id -> nested("attributes", id) : this::definition);
        }
        String fight = fights.get(event.path("encounterId").asString(""));
        if (fight != null) {
            fight(type, event, fight);
        } else if (type.equals("ACTOR_MOVED")) {
            replace(event, "from", this::definition);
            replace(event, "to", this::definition);
        }
        return event;
    }

    /** Replace what only the template of a fight can name. */
    private void fight(String type, ObjectNode event, String fight) {
        Function<String, String> zone = id -> text(fight, "/zones/" + id + "/name");
        Function<String, String> participant = id -> participant(fight, id);
        for (String field : new String[] {"zone", "from", "to"}) {
            replace(event, field, zone);
            replace(event.path("passage"), field, zone);
        }
        for (String field : new String[] {"participantId", "targetId", "recipientId", "openingStrike"}) {
            replace(event, field, participant);
        }
        event.path("order").forEach(line -> replace(line, "participantId", participant));
        event.path("lines").forEach(line -> {
            replace(line, "holderId", participant);
            replace(line, "effectId", this::definition);
        });
        replace(event, "actionId", id -> text(fight, "/actions/" + id + "/name"));
        replace(event, "objectiveId", id -> text(fight, "/objectives/" + id + "/name"));
        replace(event, "termsId", id -> {
            String field = content.terms().get(fight + "/" + id);
            return field == null ? null : text(fight, field);
        });
        replace(event, "attackId", id -> content.characters().items().containsKey(id) ? definition(id) : null);
        if (type.equals("ENCOUNTER_SETTLED")) {
            replace(event, "outcome", id -> OUTCOMES.getOrDefault(id, Map.of()).get(locale));
        }
    }

    /** What an opponent, an ally or the player's character is called in a fight, or null. */
    String participant(String fight, String id) {
        return id.equals(EncounterTemplate.PLAYER) ? hero : text(fight, "/participants/" + id + "/name");
    }

    private void items(JsonNode lines) {
        if (lines instanceof ArrayNode array) {
            array.forEach(line -> replace(line, "definitionId", this::definition));
        }
    }

    private String definition(String id) {
        return text(id, "/name");
    }

    private String text(String definition, String field) {
        return content.text(locale, definition, field).map(EventWording::phrase).orElse(null);
    }

    private String nested(String group, String id) {
        return content.nested(locale, group, id).map(EventWording::phrase).orElse(null);
    }

    /** Make an authored text part of a sentence: one line, without a full stop of its own. */
    private static String phrase(PlayPanels.Text text) {
        String line = text.text().replaceAll("[\\s\\p{Cntrl}]+", " ").strip();
        return line.endsWith(".") && !line.endsWith("..") ? line.substring(0, line.length() - 1) : line;
    }

    /** Replace one text field, when it is there and has a name. */
    private static void replace(JsonNode node, String field, Function<String, String> name) {
        if (node instanceof ObjectNode object && object.path(field).isString()) {
            String known = name.apply(object.path(field).asString());
            if (known != null && !known.isBlank()) {
                object.put(field, known);
            }
        }
    }
}
