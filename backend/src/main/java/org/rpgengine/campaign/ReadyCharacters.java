package org.rpgengine.campaign;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.Definition;
import org.rpgengine.content.PackLocalization;
import org.rpgengine.presentation.SupportedLocale;

/**
 * The ready-made characters (archetypes) a player can choose for a new playthrough, with the values creation would store
 * (P22.1-B, ADR 0072).
 *
 * <p>Every value comes from {@link CharacterCreation#resolve}, so the list cannot promise a character that creation then builds
 * differently. Only the names of the archetype, its attributes and its skills leave this projection: items, abilities, budgets,
 * rules and descriptions do not. A name of a dependency's profile is read from the pack that declares it.
 */
public final class ReadyCharacters {
    /** Any valid name; resolution needs one, and it reaches no result. */
    private static final String PLACEHOLDER = "-";

    /** Pure projection; the inputs are parameters. */
    private ReadyCharacters() {
    }

    /**
     * Project the archetypes of the entrypoint's creation profile.
     *
     * <p>An archetype that creation refuses is left out, so every listed one can be created. A sealed pack can hold one: the
     * compiler checks a rank in a dependency's skill only against the global cap of ten, creation against that skill's own.
     *
     * @param snapshot privileged compiled closure of one revision; it is not retained
     * @param locale language asked for; a text without it falls back to its pack's source language and says so
     * @return the characters in authored order, empty when the profile declares none that can be created
     * @throws IllegalStateException when the closure can create no character at all or lacks a name, a broken guarantee of the
     *         sealed content
     */
    public static List<ReadyCharacter> of(CampaignPackSnapshot snapshot, SupportedLocale locale) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(locale, "locale");
        try {
            var entry = (Map<?, ?>) snapshot.root().parsed().manifest().values().get("entrypoint");
            var creation = snapshot.resolve(snapshot.root(), (String) entry.get("creationProfile"), "creation");
            CompiledPack source = creation.source();
            var profile = creation.definition().data();
            var result = new ArrayList<ReadyCharacter>();
            for (Object declared : list(profile.get("archetypes"))) {
                String id = (String) ((Map<?, ?>) declared).get("id");
                CharacterCreation.InitialCharacter initial;
                try {
                    initial = CharacterCreation.resolve(snapshot, choices(id));
                } catch (IllegalArgumentException refused) {
                    // The untrained character shares everything with this one but its presets: when it fails too, the content is broken.
                    CharacterCreation.resolve(snapshot, choices(null));
                    continue;
                }
                var attributes = new ArrayList<Value>();
                for (Object attribute : list(profile.get("attributes"))) {
                    String key = (String) attribute;
                    attributes.add(new Value(key, name(source.localization(), attributeRule(source, key),
                            "/attributes/" + key + "/name", locale), initial.attributes().get(key)));
                }
                var skills = new ArrayList<Value>();
                for (Object reference : list(profile.get("skills"))) {
                    var skill = snapshot.resolve(source, (String) reference, "skill");
                    skills.add(new Value(skill.id(), name(skill.source().localization(), skill.definition().id(), "/name",
                            locale), initial.skills().get(skill.id())));
                }
                result.add(new ReadyCharacter(id, name(source.localization(), creation.definition().id(),
                        "/archetypes/" + id + "/name", locale), attributes, skills));
            }
            return List.copyOf(result);
        } catch (IllegalArgumentException broken) {
            throw new IllegalStateException("sealed content cannot create its ready-made characters", broken);
        }
    }

    /** The choices of one archetype, or of the untrained character for null. */
    private static CharacterChoices choices(String archetype) {
        return new CharacterChoices(PLACEHOLDER, archetype, Map.of(), Map.of(), null, null);
    }

    /** The rule definition of one pack that declares an attribute; the compiler requires exactly one. */
    private static String attributeRule(CompiledPack pack, String attribute) {
        return pack.definitions().stream()
                .filter(definition -> definition.kind().equals("rule") && "attributes".equals(definition.data().get("ruleType"))
                        && list(definition.data().get("attributes")).stream()
                                .anyMatch(entry -> attribute.equals(((Map<?, ?>) entry).get("id"))))
                .map(Definition::id).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("attribute has no profile rule definition"));
    }

    /** Resolve a required name; these kinds of definition cannot be marked secret, so every name is public. */
    private static Name name(PackLocalization texts, String definition, String field, SupportedLocale locale) {
        var text = texts.resolve(definition, field, locale.tag());
        return new Name(text.text().strip(), text.locale(), text.fallback());
    }

    /** Read an optional compiled array; an absent one is empty. */
    private static List<?> list(Object value) {
        return value instanceof List<?> values ? values : List.of();
    }

    /**
     * One ready-made character.
     *
     * @param archetypeId the value {@code choices.archetypeId} of {@code POST /api/v1/campaigns} accepts
     * @param attributes every attribute of the profile, in authored order
     * @param skills every skill the profile allows, in authored order, 0 for an untrained one
     */
    public record ReadyCharacter(String archetypeId, Name name, List<Value> attributes, List<Value> skills) {
        /** Detach the lists. */
        public ReadyCharacter {
            Objects.requireNonNull(archetypeId, "archetypeId");
            Objects.requireNonNull(name, "name");
            attributes = List.copyOf(attributes);
            skills = List.copyOf(skills);
        }
    }

    /** One attribute or skill with its starting value; {@code id} is canonical. */
    public record Value(String id, Name name, int value) {
        /** Require the identity and its name. */
        public Value {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
        }
    }

    /** Text with the language it is really in; {@code fallback} is true when that is not the language asked for. */
    public record Name(String text, String locale, boolean fallback) {
        /** Require the text and its language. */
        public Name {
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(locale, "locale");
        }
    }
}
