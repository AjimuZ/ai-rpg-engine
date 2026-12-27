package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.narration.SceneReader.Moment;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What was said in the latest commits, for whoever did not tell it (P22.6-C, ADR 0082). A line said to one person is answered in that
 * person's own conversation, so the narrator's one does not have it; and the narrator lets people speak in scenes that their own
 * conversation does not have. {@link Recall} leaves the latest {@value Recall#FRESH} commits out, because it takes them for present in
 * the conversation; these facts fill what is not. Everything told here was already shown to the player, and nothing the owner has
 * corrected since is told again, nor anything of a romance while the player has turned romance off.
 */
final class LatelySaid {
    /** Most exchanges told. */
    static final int MAX = 3;
    /** Longest quotation of what the player's character said. */
    static final int MAX_SAID = 160;
    /** Longest quotation of what was told then. */
    static final int MAX_TOLD = 300;
    /** Start of the identity of these facts. */
    static final String PREFIX = "recent.";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** Publications of the latest commits before one, the newest first, with the words of the player that they followed. */
    private static final String PUBLISHED = "select n.operation_id, n.passage_locale, n.passages::text, e.payload ->> 'text', "
            + "e.payload ->> 'recipientActorId', actor_name_for(?, a) from narration_publication n left join campaign_event e on "
            + "e.campaign_id = n.campaign_id and e.operation_id = n.operation_id and e.visibility = 'PUBLIC' and e.event_type = "
            + "'SPEECH_DELIVERED' left join actor a on a.campaign_id = n.campaign_id and a.id::text = e.payload ->> "
            + "'recipientActorId' where n.campaign_id = ? and n.committed_revision < ? and n.committed_revision > ? and "
            + Romances.NARRATION_MAY_BE_TOLD + " and ";

    private final JdbcTemplate jdbc;

    /** @param jdbc JDBC access joined to the caller's snapshot */
    LatelySaid(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * One passage told then.
     *
     * @param speaker what the player called who says it, or null for the narrator's prose
     * @param text one line
     */
    record Line(String speaker, String text) {
    }

    /**
     * One operation as it was shown.
     *
     * @param operation its identity
     * @param listener whom the player's character spoke to, or null when it did not speak
     * @param said what it said, or null
     * @param told what was told then
     * @param toldIn language of what was told
     */
    record Exchange(UUID operation, String listener, String said, List<Line> told, SupportedLocale toldIn) {
        /** Freeze the lines. */
        Exchange {
            told = List.copyOf(told);
        }
    }

    /**
     * Read what the narrator did not tell itself.
     *
     * @param moment campaign, player's character and language of the narration
     * @param revision commit being narrated, which can be older than the campaign's current one
     * @param narrator template of the narrator's contract, which marks what it told itself
     * @param withdrawn operations nobody may go on from ({@link RecallReader#withdrawn(Moment, long, long)})
     * @return the facts, the oldest first
     */
    List<PublicFact> untold(Moment moment, long revision, String narrator, Set<UUID> withdrawn) {
        return facts(exchanges("n.template_hash <> ?", moment.player(), moment.campaign(), revision, narrator, passage -> true).stream()
                .filter(exchange -> !withdrawn.contains(exchange.operation())).toList(), moment.playerName(), moment.locale());
    }

    /**
     * Read the latest exchanges in which a person spoke. Of what was told then only that person's own words are kept: the prose around
     * them belongs to the player.
     *
     * @param campaign campaign scope
     * @param player the player's character
     * @param person who spoke
     * @param revision commit being answered
     * @return the exchanges, the newest first
     */
    List<Exchange> with(UUID campaign, UUID player, UUID person, long revision) {
        return exchanges("exists (select 1 from jsonb_array_elements(n.passages) p where p.value ->> 'speakerActorId' = ?)", player,
                campaign, revision, person.toString(),
                passage -> person.toString().equals(passage.path("speakerActorId").asString("")));
    }

    /** Read the newest publications that meet a condition with one text parameter. */
    private List<Exchange> exchanges(String condition, UUID player, UUID campaign, long revision, String parameter,
            Predicate<JsonNode> kept) {
        return jdbc.query(PUBLISHED + condition + " order by n.committed_revision desc limit " + MAX, (row, index) -> {
            var told = new ArrayList<Line>();
            for (JsonNode passage : JSON.readTree(row.getString(3))) {
                String text = SceneCard.line(passage.path("text").asString(""));
                if (text != null && kept.test(passage)) {
                    told.add(new Line(SceneCard.line(passage.path("speakerName").asString("")), text));
                }
            }
            String listener = SceneCard.line(row.getString(6));
            return new Exchange(row.getObject(1, UUID.class), listener, listener == null ? null : SceneCard.line(row.getString(4)),
                    told, SupportedLocale.fromTag(row.getString(2)));
        }, player, campaign, revision, revision - Recall.FRESH, parameter);
    }

    /**
     * Word some exchanges.
     *
     * @param newest the exchanges, the newest first
     * @param player name of the player's character
     * @param locale language of the narration
     * @return one fact for each that has something to tell, the oldest first
     */
    static List<PublicFact> facts(List<Exchange> newest, String player, SupportedLocale locale) {
        var facts = new ArrayList<PublicFact>();
        for (Exchange exchange : newest.reversed()) {
            String text = word(exchange, player, locale);
            if (text != null) {
                facts.add(new PublicFact(PREFIX + (facts.size() + 1), text));
            }
        }
        return List.copyOf(facts);
    }

    /** One exchange as one line, or null when nothing is left to quote. */
    private static String word(Exchange exchange, String player, SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        var parts = new ArrayList<String>();
        if (exchange.said() != null) {
            parts.add(SceneCard.shorten(player, SceneCard.MAX_LABEL) + (it ? " a " : " to ")
                    + SceneCard.shorten(exchange.listener(), SceneCard.MAX_LABEL) + ": \""
                    + SceneCard.shorten(exchange.said(), MAX_SAID) + "\".");
        }
        if (!exchange.told().isEmpty()) {
            String told = SceneCard.shorten(exchange.told().stream().map(line -> line.speaker() == null ? line.text()
                    : line.speaker() + ": “" + line.text() + "”").collect(Collectors.joining(" ")), MAX_TOLD);
            parts.add((it ? "Racconto di allora" : "As told then")
                    + SceneCard.foreign(new SceneCard.Text(told, exchange.toldIn()), locale) + ": \"" + told + "\".");
        }
        return parts.isEmpty() ? null : (it ? "Poco prima. " : "Shortly before. ") + String.join(" ", parts);
    }
}
