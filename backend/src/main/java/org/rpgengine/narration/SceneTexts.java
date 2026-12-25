package org.rpgengine.narration;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.PackLocalization;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestRules;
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
 * <p>Only fields the pack compiler lists as player text are held, so an NPC's goals, persona and boundaries and the authored
 * facts of a definition cannot be read here at all. A revision that cannot be loaded yields {@link Optional#empty()}: the card then states what the
 * campaign itself stores and names no place, role, quest or condition.
 */
@Service
class SceneTexts {
    /** Retained revisions. */
    static final int CACHE_ENTRIES = 16;
    private static final System.Logger LOG = System.getLogger(SceneTexts.class.getName());

    private final PackRegistry packs;
    private final TransactionTemplate reads;
    private final Map<UUID, Content> cache = new LinkedHashMap<>(CACHE_ENTRIES, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Content> eldest) {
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
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("scene texts must not extend a caller transaction");
        }
        synchronized (cache) {
            Content cached = cache.get(revision);
            if (cached != null) {
                return Optional.of(cached);
            }
        }
        Content loaded;
        try {
            loaded = reads.execute(status -> {
                try {
                    CampaignPackSnapshot snapshot = packs.loadForCampaign(adventure, revision);
                    return new Content(QuestRules.from(snapshot), snapshot.root().localization(), spoken(snapshot.root()));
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

    /**
     * What identifies the texts of one voice.
     *
     * @param address Italian form of address ({@code tu}, {@code lei} or {@code voi}), or null
     * @param lines identities of the sample lines, in the author's order
     */
    record Spoken(String address, List<String> lines) {
    }

    /**
     * Detached texts of one revision.
     *
     * @param quests quest rules of the whole pinned closure, which say what is secret
     * @param localization compiled text of the root pack
     * @param voices declared voices of the root pack by definition ID
     */
    record Content(QuestRules quests, PackLocalization localization, Map<String, Spoken> voices) {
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
