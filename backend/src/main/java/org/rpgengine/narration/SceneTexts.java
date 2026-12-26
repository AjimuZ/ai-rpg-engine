package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.content.CampaignCalendar;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.PackLocalization;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.inference.contract.CharacterReplyContext.Persona;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestRules;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.world.RelationshipRules;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Public texts and quest rules of a sealed content revision, for the scene card (P22.2). A revision never changes, so the cache
 * needs no invalidation; it keeps at most {@value #CACHE_ENTRIES} revisions and drops the least recently used.
 *
 * <p>{@link Content} holds only fields the pack compiler lists as player text, so an NPC's goals, persona and boundaries and the authored
 * facts of a definition cannot be read from it at all. Since P22.6-C {@link #hidden} gives the persona, the boundaries and the bond of
 * the people apart from it, for the answer of that one person and for nobody else, and the authored facts, which are only compared with
 * that answer and never given to anybody. Of the authored moments (P22.11-B) it gives the narrator the choices that depend on no
 * condition and the author's brief, by the canonical ID of the moment, and nothing of what would follow. A revision that cannot be loaded
 * yields {@link Optional#empty()}: the card then states what the campaign itself stores and names no place, role, quest or condition.
 */
@Service
class SceneTexts {
    /** Retained revisions. */
    static final int CACHE_ENTRIES = 16;
    private static final System.Logger LOG = System.getLogger(SceneTexts.class.getName());

    private final PackRegistry packs;
    private final TransactionTemplate reads;
    private final Map<UUID, Loaded> cache = new LinkedHashMap<>(CACHE_ENTRIES, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Loaded> eldest) {
            return size() > CACHE_ENTRIES;
        }
    };

    /**
     * @param packs registry that reparses and verifies sealed revision bytes
     * @param manager shared transaction manager
     */
    SceneTexts(PackRegistry packs, PlatformTransactionManager manager) {
        this.packs = Objects.requireNonNull(packs, "packs");
        reads = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        reads.setReadOnly(true);
        // Short, because a narration job loads it inside its lease, before the narrator's own budget starts.
        reads.setTimeout(10);
    }

    /**
     * Load the texts of a campaign's pinned revision.
     *
     * @param adventure adventure owning the revision
     * @param revision the campaign's pinned content revision
     * @return the texts, or empty when the revision cannot be loaded now, also because storage fails or takes too long: the
     *         texts are background, and an action is narrated without them rather than not at all
     * @throws IllegalStateException inside an ambient transaction
     */
    Optional<Content> load(UUID adventure, UUID revision) {
        return loaded(adventure, revision).map(Loaded::content);
    }

    /**
     * Load what no text for the player or the narrator may hold: who the people of a campaign's pinned revision are inside, and its facts.
     *
     * @param adventure adventure owning the revision
     * @param revision the campaign's pinned content revision
     * @return both, or empty when {@link #load} is
     * @throws IllegalStateException inside an ambient transaction
     */
    Optional<Hidden> hidden(UUID adventure, UUID revision) {
        return loaded(adventure, revision).map(Loaded::hidden);
    }

    /** Both parts of a revision, from the cache or the registry. */
    private Optional<Loaded> loaded(UUID adventure, UUID revision) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("scene texts must not extend a caller transaction");
        }
        synchronized (cache) {
            Loaded cached = cache.get(revision);
            if (cached != null) {
                return Optional.of(cached);
            }
        }
        Loaded loaded;
        try {
            loaded = reads.execute(status -> {
                try {
                    CampaignPackSnapshot snapshot = packs.loadForCampaign(adventure, revision);
                    return new Loaded(new Content(QuestRules.from(snapshot), snapshot.root().localization(),
                            spoken(snapshot.root()), BondView.rules(snapshot), CampaignCalendar.of(snapshot), staged(snapshot)),
                            new Hidden(minds(snapshot.root()), facts(snapshot)));
                } catch (IllegalArgumentException | IllegalStateException | ClassCastException unavailable) {
                    // Unsealed or changed bytes or an unavailable ruleset.
                    status.setRollbackOnly();
                    return null;
                }
            });
        } catch (DataAccessException | TransactionException failed) {
            // Not cached, so the next narration tries again. A database that is down fails the caller's own snapshot next.
            LOG.log(System.Logger.Level.WARNING, "Scene texts are not available, the scene is told without them: {0}",
                    failed.getClass().getSimpleName());
            return Optional.empty();
        }
        if (loaded != null) {
            synchronized (cache) {
                cache.put(revision, loaded);
            }
        }
        return Optional.ofNullable(loaded);
    }

    /** The parts of every declared voice that are not text of their own. */
    @SuppressWarnings("unchecked")
    private static Map<String, Spoken> spoken(CompiledPack pack) {
        var voices = new HashMap<String, Spoken>();
        for (var definition : pack.definitions()) {
            if (definition.kind().equals("npc") && definition.data().get("voice") instanceof Map<?, ?> voice) {
                var lines = (List<Map<String, Object>>) ((Map<String, Object>) voice).getOrDefault("lines", List.of());
                voices.put(definition.id(), new Spoken((String) voice.get("address"),
                        lines.stream().map(line -> (String) line.get("id")).toList()));
            }
        }
        return Map.copyOf(voices);
    }

    /** Who every NPC of a pack is inside; one without a card has empty lists, because anybody can answer. */
    private static Map<String, Mind> minds(CompiledPack pack) {
        var minds = new HashMap<String, Mind>();
        for (var definition : pack.definitions()) {
            if (definition.kind().equals("npc")) {
                var data = definition.data();
                minds.put(definition.id(), new Mind(data.get("persona") instanceof Map<?, ?> persona
                        ? new Persona(lines(persona.get("traits")), lines(persona.get("values")), lines(persona.get("fears")),
                                lines(persona.get("never"))) : null, lines(data.get("boundaries")),
                        data.get("relationship") instanceof Map<?, ?> declared ? RelationshipRules.of(declared) : null));
            }
        }
        return Map.copyOf(minds);
    }

    /** What the narrator may know of every moment of a closure, by canonical ID. */
    static Map<String, Staged> staged(CampaignPackSnapshot snapshot) {
        var moments = new HashMap<String, Staged>();
        for (CompiledPack pack : snapshot.packs().values()) {
            for (var definition : pack.definitions()) {
                if (!definition.kind().equals("anchor")) {
                    continue;
                }
                var data = definition.data();
                var choices = new ArrayList<Map<SupportedLocale, SceneCard.Text>>();
                for (Object entry : data.get("choices") instanceof List<?> declared ? declared : List.of()) {
                    var choice = (Map<?, ?>) entry;
                    if (choice.get("when") == null) {
                        choices.add(words(pack, definition.id(), "/choices/" + choice.get("id") + "/text"));
                    }
                }
                moments.put(snapshot.resolve(pack, definition.id(), "anchor").id(), new Staged(choices,
                        data.get("brief") == null ? Map.of() : words(pack, definition.id(), "/brief")));
            }
        }
        return Map.copyOf(moments);
    }

    /** One authored text as one line in every language, or in none when it is not readable. */
    private static Map<SupportedLocale, SceneCard.Text> words(CompiledPack pack, String definition, String field) {
        var words = new EnumMap<SupportedLocale, SceneCard.Text>(SupportedLocale.class);
        for (SupportedLocale locale : SupportedLocale.values()) {
            var resolved = pack.localization().resolve(definition, field, locale.tag());
            String line = SceneCard.line(resolved.text());
            if (line != null) {
                words.put(locale, new SceneCard.Text(line, SupportedLocale.fromTag(resolved.locale())));
            }
        }
        return Map.copyOf(words);
    }

    /** Every fact of a closure, also one that nobody can tell, whatever visibility it declares: a player reads a fact when it is told. */
    static List<Fact> facts(CampaignPackSnapshot snapshot) {
        var facts = new ArrayList<Fact>();
        for (CompiledPack pack : snapshot.packs().values()) {
            for (var definition : pack.definitions()) {
                if (!Set.of("npc", "location").contains(definition.kind())
                        || !(definition.data().get("facts") instanceof List<?> declared)) {
                    continue;
                }
                String owner = snapshot.resolve(pack, definition.id(), definition.kind()).id();
                for (Object entry : declared) {
                    var fact = (Map<?, ?>) entry;
                    String id = (String) fact.get("id");
                    var texts = new LinkedHashSet<String>();
                    texts.add((String) fact.get("text"));
                    // Only a fact with an identity can be translated.
                    for (SupportedLocale locale : id == null ? new SupportedLocale[0] : SupportedLocale.values()) {
                        texts.add(pack.localization().resolve(definition.id(), "/facts/" + id + "/text", locale.tag()).text());
                    }
                    facts.add(new Fact(id == null ? null : KnowledgeRefs.fact(owner, id), List.copyOf(texts)));
                }
            }
        }
        return List.copyOf(facts);
    }

    /** Read an optional list of authored texts, each as one line. */
    private static List<String> lines(Object texts) {
        return texts instanceof List<?> list ? list.stream().map(text -> SceneCard.line((String) text)).filter(Objects::nonNull)
                .toList() : List.of();
    }

    /**
     * Who somebody is inside, for their own answer only (ADR 0075, ADR 0082).
     *
     * @param persona traits, values, fears and what they never become, or null when the pack does not say
     * @param boundaries what they refuse, possibly nothing
     * @param bond how what happens moves them, or null when nothing does
     */
    record Mind(Persona persona, List<String> boundaries, RelationshipRules bond) {
    }

    /**
     * One authored fact.
     *
     * @param ref the reference a claim about it stores, or null when nobody can tell it
     * @param texts its words in every language the pack has
     */
    record Fact(String ref, List<String> texts) {
    }

    /**
     * What stays out of every text for the player.
     *
     * @param minds one entry for each NPC of the root pack by definition ID
     * @param facts the facts of the whole pinned closure
     */
    record Hidden(Map<String, Mind> minds, List<Fact> facts) {
    }

    /** Both parts of one revision. */
    private record Loaded(Content content, Hidden hidden) {
    }

    /**
     * What identifies the texts of one voice.
     *
     * @param address Italian form of address ({@code tu}, {@code lei} or {@code voi}), or null
     * @param lines identities of the sample lines, in the author's order
     */
    record Spoken(String address, List<String> lines) {
    }

    /**
     * What the narrator may know of an authored moment (P22.11-B).
     *
     * @param choices what the player can decide, by language, in the author's order. A choice with a condition is left out: only the rule
     *        gate says whether the player is offered it, and the narrator must not hint at one that is not
     * @param brief how the author wants it told, by language; empty when the author leaves it to the narrator
     */
    record Staged(List<Map<SupportedLocale, SceneCard.Text>> choices, Map<SupportedLocale, SceneCard.Text> brief) {
        /** A moment of a revision whose texts cannot be read now. */
        static final Staged UNREAD = new Staged(List.of(), Map.of());

        /** Freeze both parts. */
        Staged {
            choices = List.copyOf(choices);
            brief = Map.copyOf(brief);
        }
    }

    /**
     * Detached texts of one revision.
     *
     * @param quests quest rules of the whole pinned closure, which say what is secret
     * @param localization compiled text of the root pack
     * @param voices declared voices of the root pack by definition ID
     * @param bonds relationship rules of the whole closure by canonical NPC definition ID, only for {@link BondView}
     * @param calendar what the closure calls the hour and the day (P22.10)
     * @param moments what the narrator may know of the authored moments of the whole closure, by canonical ID
     */
    record Content(QuestRules quests, PackLocalization localization, Map<String, Spoken> voices,
            Map<String, RelationshipRules> bonds, WorldCalendar calendar, Map<String, Staged> moments) {
        /**
         * Read how an NPC of the root pack speaks.
         *
         * @param locale language of the narration
         * @param definition definition ID, or null
         * @return the voice, or null when none is declared or it is not public
         */
        SceneCard.Voice voice(SupportedLocale locale, String definition) {
            Spoken spoken = definition == null ? null : voices.get(definition);
            SceneCard.Text manner = spoken == null ? null : text(locale, definition, "/voice/manner");
            return manner == null ? null : new SceneCard.Voice(manner, text(locale, definition, "/voice/avoid"),
                    spoken.address(), spoken.lines().stream()
                            .map(line -> text(locale, definition, "/voice/lines/" + line + "/text"))
                            .filter(Objects::nonNull).toList());
        }

        /**
         * Read one text field of a root-pack definition.
         *
         * @param locale language of the narration
         * @param definition definition ID, or null; a dependency's qualified ID has no text here
         * @param field text field pointer such as {@code /name}
         * @return the text as one line, or null when it is missing, blank or not public
         */
        SceneCard.Text text(SupportedLocale locale, String definition, String field) {
            if (definition == null || definition.contains("#")) {
                return null;
            }
            try {
                var resolved = localization.resolve(definition, field, locale.tag());
                String line = "public".equals(resolved.visibility()) ? SceneCard.line(resolved.text()) : null;
                return line == null ? null : new SceneCard.Text(line, SupportedLocale.fromTag(resolved.locale()));
            } catch (IllegalArgumentException missing) {
                // A field the pack does not declare simply has no text.
                return null;
            }
        }
    }
}
