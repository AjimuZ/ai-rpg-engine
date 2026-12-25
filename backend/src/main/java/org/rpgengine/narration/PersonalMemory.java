package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.narration.SceneCard.Text;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.Episodes;

/**
 * What one person remembers when they answer (P22.6-C, ADR 0082): chooses among their own memories and words them as background facts
 * of their own audience. Pure functions; {@link PersonalMemoryReader} reads the memories.
 *
 * <p><b>Which.</b> First up to {@value #MAX_PINNED} pinned ones: the oldest, which is how the two met, and the newest. Then up to
 * {@value #MAX_OTHERS} of the rest, the best first by the words they share with what was just said, by happening here, by concerning
 * somebody who is here now, and by age. They are told in the order they happened.
 *
 * <p><b>What is missing is said.</b> A person must not deny what they were not told they remember, so {@value #MORE} is added when
 * memories were left out or when the campaign is older than these records; and {@value #NONE} says that there is no earlier meeting.
 */
final class PersonalMemory {
    /** Most pinned memories told as such. */
    static final int MAX_PINNED = 6;
    /** Most other memories. */
    static final int MAX_OTHERS = 4;
    /** Rendered size of all of them: 1,500 tokens at the estimator's two bytes a token. */
    static final int MAX_BYTES = 3_000;
    /** Longest statement of what happened. */
    static final int MAX_HAPPENED = 320;
    /** Longest quotation of what the person said then. */
    static final int MAX_SAID = 160;
    /** Start of the identity of these facts. */
    static final String PREFIX = "memory.";
    /** Identity of the fact that says there are other memories. */
    static final String MORE = PREFIX + "more";
    /** Identity of the fact that says there is no earlier one. */
    static final String NONE = PREFIX + "none";
    /** Days after which a memory counts half as much for its age. */
    private static final double FADING_DAYS = 7;

    /** Pure functions only. */
    private PersonalMemory() {
    }

    /**
     * What one operation left with the person.
     *
     * @param operation its identity
     * @param revision commit it comes from
     * @param pinned whether later memories never crowd it out
     * @param here whether it happened where the person is now
     * @param with whether it concerns somebody else who is here now
     * @param days world days since then
     * @param worth how much of what was just said it shares, 0 for nothing
     */
    record Candidate(UUID operation, long revision, boolean pinned, boolean here, boolean with, long days, double worth) {
    }

    /**
     * Choose what is told.
     *
     * @param candidates every memory, one for each operation, in any order
     * @return the chosen ones, the most important first
     */
    static List<Candidate> choose(Collection<Candidate> candidates) {
        var pinned = candidates.stream().filter(Candidate::pinned)
                .sorted(Comparator.comparingLong(Candidate::revision).reversed()).toList();
        var chosen = new ArrayList<Candidate>();
        if (!pinned.isEmpty()) {
            chosen.add(pinned.getLast());
            chosen.addAll(pinned.subList(0, Math.min(pinned.size() - 1, MAX_PINNED - 1)));
        }
        var taken = new HashSet<>(chosen);
        double best = candidates.stream().mapToDouble(Candidate::worth).max().orElse(0);
        candidates.stream().filter(candidate -> !taken.contains(candidate))
                .sorted(Comparator.comparingDouble((Candidate candidate) -> -score(candidate, best))
                        .thenComparing(Comparator.comparingLong(Candidate::revision).reversed()))
                .limit(MAX_OTHERS).forEach(chosen::add);
        return List.copyOf(chosen);
    }

    /** Words count most, then the place and the people, which weigh the same; age decides among memories that are otherwise alike. */
    private static double score(Candidate candidate, double best) {
        return (best > 0 ? 3 * candidate.worth() / best : 0) + (candidate.here() ? 1 : 0) + (candidate.with() ? 1 : 0)
                + 1 / (1 + candidate.days() / FADING_DAYS);
    }

    /**
     * One memory ready to be worded.
     *
     * @param revision commit it comes from
     * @param day world day
     * @param place public name of where it happened, or null
     * @param role how the person comes to it
     * @param noticed whether the player's character saw the person there
     * @param happened what happened, stated from the public events
     * @param said what the person said then, or null
     * @param saidIn language of what the person said, or null without it
     */
    record Memory(long revision, long day, Text place, Episodes.Role role, boolean noticed, String happened, String said,
            SupportedLocale saidIn) {
    }

    /**
     * Word the memories.
     *
     * @param memories the chosen ones, the most important first
     * @param person name of who remembers
     * @param player name of the player's character
     * @param more whether the person has others that are not listed
     * @param known whether something else in the context already tells of an earlier meeting
     * @param locale language of the answer
     * @return the facts in the order things happened, within {@value #MAX_BYTES} bytes
     */
    static List<PublicFact> facts(List<Memory> memories, String person, String player, boolean more, boolean known,
            SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        String name = SceneCard.shorten(person, SceneCard.MAX_LABEL);
        String other = SceneCard.shorten(player, SceneCard.MAX_LABEL);
        var rest = new PublicFact(MORE, it ? name + " ha con " + other + " altri ricordi che non compaiono qui."
                : name + " has other memories of " + other + " that are not listed here.");
        // The closing remark keeps its room, because whether it is needed is known only at the end.
        int left = MAX_BYTES - SceneCard.cost(rest.id(), rest.text());
        boolean dropped = more;
        var told = new ArrayList<Memory>();
        for (Memory memory : memories) {
            // Every identity of a memory is at most this long.
            int cost = SceneCard.cost(PREFIX + "00", word(memory, name, other, locale));
            if (cost > left) {
                dropped = true;
            } else {
                left -= cost;
                told.add(memory);
            }
        }
        told.sort(Comparator.comparingLong(Memory::revision));
        var facts = new ArrayList<PublicFact>();
        for (Memory memory : told) {
            facts.add(new PublicFact(PREFIX + (facts.size() + 1), word(memory, name, other, locale)));
        }
        if (dropped) {
            facts.add(rest);
        } else if (facts.isEmpty() && !known) {
            facts.add(new PublicFact(NONE, it ? "Prima di queste parole " + name + " non ha ricordi di " + other + "."
                    : "Before these words " + name + " has no memory of " + other + "."));
        }
        return List.copyOf(facts);
    }

    /** One memory as one line. */
    private static String word(Memory memory, String person, String player, SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        var line = new StringBuilder(it ? "Ricordo del giorno " : "Memory of day ").append(memory.day());
        if (memory.place() != null) {
            line.append(" (").append(SceneCard.shorten(memory.place().value(), SceneCard.MAX_LABEL))
                    .append(SceneCard.foreign(memory.place(), locale)).append(')');
        }
        line.append(": ").append(SceneCard.shorten(memory.happened(), MAX_HAPPENED));
        if (memory.role() == Episodes.Role.TOLD) {
            line.append(it ? " " + person + " era altrove e lo ha saputo." : " " + person + " was elsewhere and learned of it.");
        } else if (memory.role() == Episodes.Role.WITNESS) {
            line.append(it ? " " + person + " era sul posto." : " " + person + " stood by.");
        }
        if (memory.role() != Episodes.Role.TOLD && !memory.noticed()) {
            line.append(it ? " " + player + " non lo ha notato e non lo sa." : " " + player + " did not notice, and does not know.");
        }
        if (memory.said() != null) {
            line.append(' ').append(person)
                    .append(SceneCard.foreign(new Text(memory.said(), memory.saidIn()), locale)).append(": “")
                    .append(SceneCard.shorten(memory.said(), MAX_SAID)).append('”');
        }
        return line.toString();
    }
}
