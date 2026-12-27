package org.rpgengine.intent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.commands.ExplorationOptions;
import org.rpgengine.inference.contract.DisclosureGuard;
import org.rpgengine.inference.contract.GlossaryTerm;
import org.rpgengine.inference.contract.IntentContext;
import org.rpgengine.inference.contract.IntentKind;
import org.rpgengine.inference.contract.KnownActor;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.contract.TaskBinding;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.memory.PackGlossaries;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.Romances;
import org.springframework.stereotype.Component;

/**
 * Builds what an interpretation is told (P08.8-D): the player's words, the options {@link ExplorationOptions} lists for them, the
 * place, and the passages the player read last, so that "answer her" can be understood. Everything in it was already shown to the
 * player or is what the page lists; nothing privileged is read except the phrases an output must not repeat, which are never sent.
 *
 * <p>A blocked ability is offered too, so that naming it gets the engine's own reason instead of "no such ability". Whether a
 * proposal may happen is decided by the rules, never here.
 */
@Component
public class IntentContextAssembler {
    /** Identity of the permission policy the context follows; it separates these tasks from every other session. */
    static final String POLICY = "rpgengine.intent.public-policy.v1";
    private static final String POLICY_HASH = sha256(POLICY);
    /** Most explicit targets a typed ability use can name. */
    private static final int MAX_TARGETS = 8;

    private final PackGlossaries glossaries;
    private final ContextAssembler knowledge;

    /**
     * @param glossaries public names and terminology of the pinned pack
     * @param knowledge reader of the phrases an output must not repeat
     */
    public IntentContextAssembler(PackGlossaries glossaries, ContextAssembler knowledge) {
        this.glossaries = Objects.requireNonNull(glossaries, "glossaries");
        this.knowledge = Objects.requireNonNull(knowledge, "knowledge");
    }

    /**
     * The reading of an earlier question that the player chose. An empty set of identities leaves that kind of option open.
     *
     * @param kind the only intention left
     * @param destinationIds canonical places the reading named
     * @param abilityIds canonical abilities the reading named
     * @param actorIds people the reading named
     * @param question what the player was asked
     * @param answer the reading's own label
     */
    record Narrowed(IntentKind kind, Set<String> destinationIds, Set<String> abilityIds, Set<UUID> actorIds, String question,
            String answer) {
        /** Require the parts and freeze the identities. */
        Narrowed {
            Objects.requireNonNull(kind, "kind");
            destinationIds = Set.copyOf(destinationIds);
            abilityIds = Set.copyOf(abilityIds);
            actorIds = Set.copyOf(actorIds);
            Objects.requireNonNull(question, "question");
            Objects.requireNonNull(answer, "answer");
        }
    }

    /** What an interpretation can start from. */
    sealed interface Assembly {
        /** A context, and the names it uses for places and abilities. */
        record Ready(IntentContext context, IntentAliases aliases) implements Assembly { }

        /** Nothing the player could mean is possible now, so there is nothing to ask. */
        record Nothing() implements Assembly { }
    }

    /**
     * Build the context of one interpretation. Must be called outside a transaction.
     *
     * @param adventure adventure that owns the campaign
     * @param campaign campaign the caller authorized
     * @param scene its options, which must be available, and what the player read last
     * @param words the player's words, as {@link #words} returns them
     * @param narrowed the reading the player chose, or null for a first request
     * @return the context, or that there is nothing to choose from
     * @throws IllegalArgumentException when a name or passage cannot be carried by the contract
     * @throws IllegalStateException inside an ambient transaction or when the player's knowledge exceeds its bound
     */
    Assembly assemble(UUID adventure, UUID campaign, ActionReader.Scene scene, String words, Narrowed narrowed) {
        var head = scene.snapshot().head();
        var options = Objects.requireNonNull(scene.snapshot().reading().options(), "options");
        // Only a public name binds terminology, so a secret text is never looked up by its definition.
        var named = new LinkedHashSet<String>();
        var places = new LinkedHashMap<String, String>();
        var destinations = new ArrayList<IntentContext.Destination>();
        if (wanted(narrowed, IntentKind.MOVE)) {
            options.destinations().stream().map(ExplorationOptions.Destination::destinationId)
                    .filter(id -> narrowed == null || kept(narrowed.destinationIds(), id)).limit(IntentContext.MAX_OPTIONS)
                    .forEach(id -> {
                        String alias = "d" + (places.size() + 1);
                        places.put(alias, id);
                        destinations.add(new IntentContext.Destination(alias, label(adventure, head, id, named)));
                    });
        }
        var recipients = !wanted(narrowed, IntentKind.SPEAK) ? List.<KnownActor>of() : options.people().stream()
                .filter(person -> narrowed == null || kept(narrowed.actorIds(), person.actorId()))
                .limit(IntentContext.MAX_OPTIONS).map(IntentContextAssembler::actor).toList();
        var skills = new LinkedHashMap<String, String>();
        var abilities = new ArrayList<IntentContext.AbilityOption>();
        if (wanted(narrowed, IntentKind.USE_ABILITY)) {
            var targets = new ArrayList<KnownActor>();
            targets.add(actor(options.self()));
            options.people().stream().limit(IntentContext.MAX_OPTIONS - 1).map(IntentContextAssembler::actor).forEach(targets::add);
            targets.removeIf(target -> narrowed != null && !kept(narrowed.actorIds(), target.actorId()));
            // An area has no explicit target the command could name, so it is not offered. Usable abilities come first.
            options.abilities().stream().filter(ability -> !ability.targetPolicy().equals("area"))
                    .filter(ability -> narrowed == null || kept(narrowed.abilityIds(), ability.abilityId()))
                    .sorted(Comparator.comparing(ability -> ability.blocked() != null)).limit(IntentContext.MAX_OPTIONS)
                    .forEach(ability -> {
                        String alias = "a" + (skills.size() + 1);
                        skills.put(alias, ability.abilityId());
                        int most = most(ability);
                        abilities.add(new IntentContext.AbilityOption(alias, label(adventure, head, ability.abilityId(), named), most,
                                most == 0 ? List.of() : targets));
                    });
        }
        var kinds = EnumSet.noneOf(IntentKind.class);
        if (!destinations.isEmpty()) {
            kinds.add(IntentKind.MOVE);
        }
        if (!recipients.isEmpty()) {
            kinds.add(IntentKind.SPEAK);
        }
        if (!abilities.isEmpty()) {
            kinds.add(IntentKind.USE_ABILITY);
        }
        if (wanted(narrowed, IntentKind.WAIT) && options.maxWaitSeconds() >= 1) {
            kinds.add(IntentKind.WAIT);
        }
        if (kinds.isEmpty()) {
            return new Assembly.Nothing();
        }
        var facts = facts(adventure, head, options, scene.story(), narrowed, named);
        var binding = new TaskBinding(UUID.randomUUID(), adventure, campaign, head.generation(), head.stateRevision(), head.locale(),
                head.localeRevision(), head.glossaryRevision(), head.contentHash(), Romances.policy(POLICY_HASH, scene.romance()));
        UUID player = options.self().actorId();
        return new Assembly.Ready(new IntentContext(binding, player, words, kinds, destinations, recipients, abilities,
                Math.max(1, options.maxWaitSeconds()), facts, glossary(adventure, head, named),
                new DisclosureGuard(knowledge.withheldPhrases(campaign, player)).without(words)),
                new IntentAliases(places, skills));
    }

    /**
     * Write the player's words as the contract can carry them: line ends as one line feed, every other control character as a space.
     * A proposed speech is copied from this text.
     *
     * @param text words {@link org.rpgengine.commands.TypedCommand.Speak} accepts
     * @return the words, never longer than the text
     */
    static String words(String text) {
        var plain = new StringBuilder(text.length());
        text.replace("\r\n", "\n").codePoints().map(point -> point == '\r' ? '\n'
                : point != '\n' && Character.isISOControl(point) ? ' ' : point).forEach(plain::appendCodePoint);
        return plain.toString();
    }

    /** Shorten a text to a contract bound without splitting a character. */
    static String cut(String text, int most) {
        String whole = text.strip();
        if (whole.length() <= most) {
            return whole;
        }
        return whole.substring(0, Character.isHighSurrogate(whole.charAt(most - 1)) ? most - 1 : most).stripTrailing();
    }

    /** Whether this kind of option is asked for. */
    private static boolean wanted(Narrowed narrowed, IntentKind kind) {
        return narrowed == null || narrowed.kind() == kind;
    }

    /** Whether an option stays: a reading that named none leaves all of them. */
    private static <T> boolean kept(Set<T> chosen, T option) {
        return chosen.isEmpty() || chosen.contains(option);
    }

    /** Most targets one use can name. */
    private static int most(ExplorationOptions.Ability ability) {
        return switch (ability.targetPolicy()) {
            case "self" -> 0;
            case "single" -> 1;
            default -> Math.clamp(ability.maxTargets(), 1, MAX_TARGETS);
        };
    }

    /** What the player sees as the name of a definition: its public name, or its identifier without the pack it comes from. */
    private String label(UUID adventure, ActionReader.Head head, String id, Set<String> named) {
        var name = glossaries.name(adventure, head.contentRevisionId(), head.locale(), id);
        name.ifPresent(shown -> named.add(id));
        return cut(name.map(PackGlossaries.LocalizedName::text).orElseGet(() -> id.substring(id.lastIndexOf('#') + 1)),
                KnownActor.MAX_NAME);
    }

    private static KnownActor actor(ExplorationOptions.Person person) {
        return new KnownActor(person.actorId(), cut(person.name(), KnownActor.MAX_NAME));
    }

    /** The place, the passages read last in their order, and the answer to an earlier question. */
    private List<PublicFact> facts(UUID adventure, ActionReader.Head head, ExplorationOptions.Options options,
            List<ActionReader.Line> story, Narrowed narrowed, Set<String> named) {
        boolean italian = head.locale() == SupportedLocale.IT;
        var facts = new ArrayList<PublicFact>();
        if (options.location() != null) {
            String place = label(adventure, head, options.location(), named);
            facts.add(new PublicFact("place", (italian ? "Ti trovi a: " : "You are at: ") + place + "."));
        }
        int number = 0;
        for (var line : story) {
            String text = cut(line.speaker() == null ? line.text() : line.speaker() + ": " + line.text(), PublicFact.MAX_TEXT);
            if (!text.isEmpty()) {
                facts.add(new PublicFact("story." + ++number, text));
            }
        }
        if (narrowed != null) {
            facts.add(new PublicFact("clarification", cut(italian
                    ? "Al giocatore è stato chiesto: " + narrowed.question() + " Il giocatore ha scelto: " + narrowed.answer()
                    : "The player was asked: " + narrowed.question() + " The player chose: " + narrowed.answer(), PublicFact.MAX_TEXT)));
        }
        return facts;
    }

    /** Terminology of the named definitions; without loadable content there is none. */
    private List<GlossaryTerm> glossary(UUID adventure, ActionReader.Head head, Set<String> named) {
        var terms = new LinkedHashMap<String, GlossaryTerm>();
        glossaries.bind(adventure, head.contentRevisionId(), head.locale(), named).orElse(Map.<String, List<GlossaryTerm>>of())
                .values().forEach(list -> list.forEach(term -> terms.putIfAbsent(term.termId(), term)));
        return terms.values().stream().limit(IntentContext.MAX_GLOSSARY).toList();
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
