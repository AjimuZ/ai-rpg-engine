package org.rpgengine.combatai;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.contract.TacticContext;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.knowledge.KnowledgeView;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * What a participant of a fight holds true, from that character's own knowledge view and nobody else's (P12.3-B.2).
 *
 * <p>A participant is a campaign actor when the encounter says so or when its template names the NPC it portrays and the
 * campaign has exactly one actor of that definition. Every other participant is a creature of the encounter alone and holds no
 * beliefs. The engine creates no NPC actors with a campaign yet, so today the list is empty in play.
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
        var actors = jdbc.query("select a.id from encounter_participant p join actor a on a.campaign_id = p.campaign_id "
                + "and (a.id = p.actor_id or p.actor_id is null and a.kind = 'NPC' and a.definition_id = p.frozen ->> 'npc') "
                + "where p.campaign_id = ? and p.encounter_id = ? and p.participant_id = ? limit 2",
                (row, index) -> row.getObject(1, UUID.class), campaign, encounter, participant);
        // Two actors of one definition leave open who is fighting, so neither one's knowledge is used.
        return actors.size() == 1 ? statements(knowledge.forActor(campaign, actors.getFirst()).beliefs(), locale) : List.of();
    }

    /**
     * Turn held beliefs into citable statements.
     *
     * @param beliefs current beliefs of one character
     * @param locale narrative language
     * @return the statements the character holds true, in that language and within the bounds of a fact, the latest learned first
     */
    static List<PublicFact> statements(List<KnowledgeView.HeldBelief> beliefs, SupportedLocale locale) {
        return beliefs.stream().filter(belief -> HELD.contains(belief.stance()))
                .filter(belief -> belief.claim().statement() != null && !belief.claim().statement().isBlank()
                        && belief.claim().statement().length() <= PublicFact.MAX_TEXT
                        && locale.tag().equals(belief.claim().statementLocale()))
                .sorted(Comparator.comparingLong(KnowledgeView.HeldBelief::learnedRevision).reversed())
                .limit(TacticContext.MAX_BELIEFS)
                .map(belief -> new PublicFact("belief." + belief.claim().claimId(), belief.claim().statement())).toList();
    }
}
