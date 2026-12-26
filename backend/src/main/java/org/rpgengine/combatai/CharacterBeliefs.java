package org.rpgengine.combatai;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.rpgengine.inference.contract.CombatReplyContext;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.contract.TacticContext;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.knowledge.KnowledgeView;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * What a participant of a fight holds true, from that character's own knowledge view (P12.3-B.2, P12.4-C.1). A choice may use
 * all of it, because only the engine reads the choice. Words are read by the player, so a reply gets only what the player holds
 * true as well: it can never tell the player a fact the player does not already have.
 *
 * <p>A participant is a campaign actor when the encounter says so or when its template names the NPC it portrays and the
 * campaign has exactly one actor of that definition. Every other participant is a creature of the encounter alone and holds no
 * beliefs. A campaign starts with one actor for each NPC of its packs (ADR 0070); one created before that has none, and there
 * the list is empty.
 */
@Component
public class CharacterBeliefs {
    /** What a character acts on; a rumour, a suspicion or a doubt is not held true. */
    private static final Set<Stance> HELD = EnumSet.of(Stance.KNOWS, Stance.BELIEVES);
    private final JdbcTemplate jdbc;
    private final KnowledgeView knowledge;

    /**
     * @param jdbc local persistence, for the actor behind a participant
     * @param knowledge audience-scoped knowledge reader
     */
    public CharacterBeliefs(JdbcTemplate jdbc, KnowledgeView knowledge) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.knowledge = Objects.requireNonNull(knowledge, "knowledge");
    }

    /**
     * Read the beliefs of one non-player participant.
     *
     * @param campaign campaign of the encounter
     * @param encounter the stored encounter
     * @param participant roster ID
     * @param locale narrative language; a statement in another language is left out rather than translated
     * @return at most {@link TacticContext#MAX_BELIEFS} statements, the latest learned first; empty for a participant that is
     *         no campaign actor
     * @throws IllegalStateException inside an ambient transaction or for more knowledge than the view reads
     */
    public List<PublicFact> own(UUID campaign, UUID encounter, String participant, SupportedLocale locale) {
        return actor(campaign, encounter, participant).map(self -> statements(knowledge.forActor(campaign, self).beliefs(), locale))
                .orElse(List.of());
    }

    /**
     * Read what one non-player participant may voice to the player.
     *
     * @param campaign campaign of the encounter
     * @param encounter the stored encounter
     * @param participant roster ID
     * @param player the player's actor
     * @param locale narrative language; a statement in another language is left out rather than translated
     * @return at most {@link CombatReplyContext#MAX_BELIEFS} statements both characters hold true, the latest first; empty for a
     *         participant that is no campaign actor
     * @throws IllegalStateException inside an ambient transaction or for more knowledge than the view reads
     */
    public List<PublicFact> shared(UUID campaign, UUID encounter, String participant, UUID player, SupportedLocale locale) {
        return actor(campaign, encounter, participant).map(self -> shared(knowledge.forActor(campaign, self),
                knowledge.forActor(campaign, player), locale)).orElse(List.of());
    }

    /** The campaign actor a participant stands for, or empty when there is none or more than one. */
    private Optional<UUID> actor(UUID campaign, UUID encounter, String participant) {
        var actors = jdbc.query("select a.id from encounter_participant p join actor a on a.campaign_id = p.campaign_id "
                + "and (a.id = p.actor_id or p.actor_id is null and a.kind = 'NPC' and a.definition_id = p.frozen ->> 'npc') "
                + "where p.campaign_id = ? and p.encounter_id = ? and p.participant_id = ? limit 2",
                (row, index) -> row.getObject(1, UUID.class), campaign, encounter, participant);
        // Two actors of one definition leave open who is fighting, so neither one's knowledge is used.
        return actors.size() == 1 ? Optional.of(actors.getFirst()) : Optional.empty();
    }

    /**
     * Turn held beliefs into citable statements.
     *
     * @param beliefs current beliefs of one character
     * @param locale narrative language
     * @return the statements the character holds true, in that language and within the bounds of a fact, the latest learned first
     */
    static List<PublicFact> statements(List<KnowledgeView.HeldBelief> beliefs, SupportedLocale locale) {
        return citable(held(beliefs), locale, TacticContext.MAX_BELIEFS);
    }

    /**
     * Turn what two characters both hold true into citable statements.
     *
     * @param speaker knowledge of the character that speaks
     * @param player knowledge of the character that listens
     * @param locale narrative language
     * @return the shared statements, in that language and within the bounds of a fact, the latest first
     */
    static List<PublicFact> shared(KnowledgeView.Audience speaker, KnowledgeView.Audience player, SupportedLocale locale) {
        var known = truths(player).map(truth -> truth.claim().claimId()).collect(Collectors.toSet());
        return citable(truths(speaker).filter(truth -> known.contains(truth.claim().claimId())), locale,
                CombatReplyContext.MAX_BELIEFS);
    }

    /** One claim a character holds true, with the revision it was learned at or, for common knowledge, established. */
    private record Truth(KnowledgeView.ClaimContent claim, long revision) { }

    /** Everything a character holds true: its own beliefs, and common knowledge unless it has a stance of its own on it. */
    private static Stream<Truth> truths(KnowledgeView.Audience audience) {
        return Stream.concat(held(audience.beliefs()),
                audience.common().stream().map(common -> new Truth(common.claim(), common.establishedRevision())));
    }

    private static Stream<Truth> held(List<KnowledgeView.HeldBelief> beliefs) {
        return beliefs.stream().filter(belief -> HELD.contains(belief.stance()))
                .map(belief -> new Truth(belief.claim(), belief.learnedRevision()));
    }

    private static List<PublicFact> citable(Stream<Truth> truths, SupportedLocale locale, int most) {
        return truths.filter(truth -> truth.claim().statement() != null && !truth.claim().statement().isBlank()
                        && truth.claim().statement().length() <= PublicFact.MAX_TEXT
                        && locale.tag().equals(truth.claim().statementLocale()))
                .sorted(Comparator.comparingLong(Truth::revision).reversed()).limit(most)
                .map(truth -> new PublicFact("belief." + truth.claim().claimId(), truth.claim().statement())).toList();
    }
}
