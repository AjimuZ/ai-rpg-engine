package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.PackLocalization;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.quests.QuestPredicate;

/**
 * What one NPC of the pinned content can be asked about (P22.5-A, ADR 0077). Only the pack's author writes these texts. A question
 * is shown to the player when its topic is available; a fact is kept from every reader until {@link Lessons} says it is told.
 *
 * @param topics topics in the author's order, with unique IDs
 */
record TopicRules(List<Topic> topics) {
    /** Freeze the list. */
    TopicRules {
        topics = List.copyOf(topics);
    }

    /** @return the topic with this ID, or empty */
    Optional<Topic> topic(String id) {
        return topics.stream().filter(topic -> topic.id().equals(id)).findFirst();
    }

    /**
     * One thing the NPC can be asked about.
     *
     * @param id identifier local to the NPC
     * @param ask the question, by language
     * @param when condition over what the player did and has, or null when the topic is always available
     * @param facts what the answer tells as known, in the author's order
     * @param names canonical definition IDs of the people whose name the answer gives (P22.5-B.2); with the facts 1..4, or none when
     *        it passes on rumors
     * @param rumors whether the answer is what the person has heard by then instead (P22.5-B)
     * @param deepens the stage of the bond that begins with this scene, or null for a question like any other (P22.7-B)
     */
    record Topic(String id, Map<String, Wording> ask, QuestPredicate when, List<Fact> facts, List<String> names,
            boolean rumors, Stage deepens) {
        /** Require an ID and freeze the parts. */
        Topic {
            Objects.requireNonNull(id, "id");
            ask = Map.copyOf(ask);
            facts = List.copyOf(facts);
            names = List.copyOf(names);
        }

        /**
         * @param world what the player did
         * @param pending facts of what has not happened yet ({@link Lives#pending})
         * @return whether the player can bring the topic up on these committed facts; a question whose whole answer has not happened
         *         yet does not exist, because asking it would already say something. A scene also needs the bond to be ready
         *         ({@link org.rpgengine.world.Relationships#ready})
         */
        boolean available(QuestPredicate.Facts world, Set<String> pending) {
            return (when == null || when.test(world)) && (rumors || deepens != null || !names.isEmpty()
                    || facts.stream().anyMatch(fact -> !pending.contains(fact.ref())));
        }
    }

    /**
     * A stage of a bond (P22.7-B, ADR 0084).
     *
     * @param id identifier local to the NPC
     * @param name what the two are to each other from then on, by language
     */
    record Stage(String id, Map<String, Wording> name) {
        /** Require an ID and freeze the texts. */
        Stage {
            Objects.requireNonNull(id, "id");
            name = Map.copyOf(name);
        }
    }

    /**
     * One fact an answer tells.
     *
     * @param owner canonical ID of the place or NPC the fact is about
     * @param place whether the owner is a place
     * @param id identifier local to the owner
     * @param text the fact, by language
     */
    record Fact(String owner, boolean place, String id, Map<String, Wording> text) {
        /** Require the identity and freeze the texts. */
        Fact {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(id, "id");
            text = Map.copyOf(text);
        }

        /** @return the reference a claim about this fact stores */
        String ref() {
            return KnowledgeRefs.fact(owner, id);
        }
    }

    /** A text and the language it is written in, which is the pack's own where a translation is missing. */
    record Wording(String text, String locale) {
        /** Require both parts. */
        Wording {
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(locale, "locale");
        }
    }

    /**
     * Read the validated topics of one NPC.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares the NPC and every fact it tells
     * @param npc local definition ID of the NPC
     * @param declared the {@code topics} list
     * @return the compiled topics
     */
    static TopicRules compile(CampaignPackSnapshot snapshot, CompiledPack pack, String npc, List<Map<?, ?>> declared) {
        PackLocalization texts = pack.localization();
        return new TopicRules(declared.stream().map(topic -> {
            String id = (String) topic.get("id");
            var revealed = (topic.get("reveals") instanceof List<?> list ? list : List.of()).stream().map(entry -> (Map<?, ?>) entry)
                    .toList();
            var names = revealed.stream().filter(reveal -> reveal.get("nameOf") != null)
                    .map(reveal -> snapshot.resolve(pack, (String) reveal.get("nameOf"), "npc").id()).toList();
            var facts = revealed.stream().filter(reveal -> reveal.get("nameOf") == null).map(reveal -> {
                return fact(snapshot, pack, reveal.get("of") instanceof String of ? of : npc, (String) reveal.get("fact"));
            }).toList();
            return new Topic(id, wordings(texts, npc, "/topics/" + id + "/ask"),
                    topic.get("when") == null ? null : QuestPredicate.compile(topic.get("when"), snapshot, pack), facts, names,
                    Boolean.TRUE.equals(topic.get("rumors")), topic.get("deepens") instanceof String stage
                            ? new Stage(stage, wordings(texts, npc, "/relationship/stages/" + stage + "/name")) : null);
        }).toList());
    }

    /** One validated fact of a place or an NPC of a pack, whichever its owner is. */
    static Fact fact(CampaignPackSnapshot snapshot, CompiledPack pack, String owner, String id) {
        return fact(snapshot, pack, owner, pack.definitions().stream()
                .anyMatch(known -> known.id().equals(owner) && known.kind().equals("location")), id);
    }

    /**
     * One validated fact of a pack.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares the fact
     * @param owner local ID of the place or NPC that declares it
     * @param place whether the owner is a place
     * @param id identifier local to the owner
     * @return the fact in both languages
     */
    static Fact fact(CampaignPackSnapshot snapshot, CompiledPack pack, String owner, boolean place, String id) {
        return new Fact(snapshot.resolve(pack, owner, place ? "location" : "npc").id(), place, id,
                wordings(pack.localization(), owner, "/facts/" + id + "/text"));
    }

    /** One text in both languages of the game. */
    static Map<String, Wording> wordings(PackLocalization texts, String definition, String field) {
        var english = texts.resolve(definition, field, "en");
        var italian = texts.resolve(definition, field, "it");
        return Map.of("en", new Wording(english.text(), english.locale()), "it", new Wording(italian.text(), italian.locale()));
    }
}
