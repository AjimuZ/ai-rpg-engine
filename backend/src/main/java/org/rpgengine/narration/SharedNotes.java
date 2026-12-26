package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.narration.SceneReader.Moment;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The notes in the in-game book that the player chose to share with the narrator (P22.9-C, ADR 0090).
 *
 * <p>A shared note is told as an opinion of the player about the thing on whose page it stands, and never as something that is so. A note
 * that is not shared is not read here, so it cannot reach a model. The thing is called what the player's character calls it; a note about
 * something without a public name is left out.
 */
public final class SharedNotes {
    /** Most notes one campaign shares; storage refuses one more. */
    public static final int MAX = 5;
    /** Longest shared note. */
    public static final int MAX_TEXT = 200;
    /** Longest title of what a note is about; a statement is its own title. */
    private static final int MAX_ABOUT = 80;
    /** Start of the identity of these facts. */
    static final String PREFIX = "note.";

    private final JdbcTemplate jdbc;

    /** @param jdbc JDBC access joined to the caller's snapshot */
    SharedNotes(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * Read the shared notes.
     *
     * @param moment campaign, player's character and language of the narration
     * @param content public texts of the pinned revision, or null when they could not be loaded
     * @return at most {@value #MAX} facts
     */
    List<PublicFact> read(Moment moment, SceneTexts.Content content) {
        var facts = new ArrayList<PublicFact>();
        for (var note : jdbc.query("select section, ref, note from book_page_mark where campaign_id = ? and shared order by section, ref "
                + "limit " + MAX, (row, index) -> Map.entry(List.of(row.getString(1), row.getString(2)), row.getString(3)),
                moment.campaign())) {
            String about = SceneCard.line(about(moment, content, note.getKey().getFirst(), note.getKey().getLast()));
            String text = SceneCard.line(note.getValue());
            if (about != null && text != null) {
                facts.add(new PublicFact(PREFIX + (facts.size() + 1), word(SceneCard.shorten(about, MAX_ABOUT), text,
                        moment.locale())));
            }
        }
        return List.copyOf(facts);
    }

    /** One note as one sentence that says whose it is before what it says. */
    static String word(String about, String note, SupportedLocale locale) {
        return (locale == SupportedLocale.IT ? "Opinione di chi gioca, non un fatto accertato, su " + about
                : "Opinion of the player, not an established fact, about " + about) + ": \"" + note + "\"";
    }

    /** What the page with the note is about, as its heading says it, or null. */
    private String about(Moment moment, SceneTexts.Content content, String section, String ref) {
        return switch (section) {
            case "people" -> {
                UUID person = UUID.fromString(ref);
                yield KnownNames.of(jdbc, moment.campaign(), moment.player(), List.of(person)).get(person);
            }
            case "recipes" -> first("select label from learned_recipe where campaign_id = ? and actor_id = ? and recipe_id = ? order by "
                    + "version desc limit 1", moment.campaign(), moment.player(), ref);
            case "tales" -> first("select statement from knowledge_claim where campaign_id = ? and id = ? and superseded_revision is null",
                    moment.campaign(), UUID.fromString(ref));
            case "endings" -> first("select payload ->> 'name' from campaign_event where campaign_id = ? and event_type = 'ENDING_REACHED' "
                    + "and payload ->> 'momentId' = ? order by sequence limit 1", moment.campaign(), ref);
            case "adversaries" -> {
                int split = ref.lastIndexOf('/');
                yield name(moment, content, ref.substring(0, split), "/participants/" + ref.substring(split + 1) + "/name");
            }
            default -> name(moment, content, ref, "/name");
        };
    }

    private String first(String query, Object... parameters) {
        var found = jdbc.queryForList(query, String.class, parameters);
        return found.isEmpty() ? null : found.getFirst();
    }

    private static String name(Moment moment, SceneTexts.Content content, String definition, String field) {
        var name = content == null ? null : content.text(moment.locale(), definition, field);
        return name == null ? null : name.value();
    }
}
