package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.rpgengine.content.PackCompiler;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import tools.jackson.databind.json.JsonMapper;

/**
 * The scene card of one narration (P22.2, ADR 0073): what the player's character has around it, worded as background facts the
 * narrator may use and need not tell. Pure functions over a {@link Scene} that {@link SceneReader} has already limited to what
 * the player may know; nothing here decides visibility.
 *
 * <p><b>Order.</b> The place, the world day and part of the day, the authored moment that waits for the player or was just told
 * (P22.11-B), up to {@value #MAX_PEOPLE} people, up to {@value #MAX_PROMISES} promises, what is between the player and up to
 * {@value #MAX_PEOPLE} people present, up to {@value #MAX_QUESTS} quests, the player's conditions, and the next thing everybody knows to
 * be coming within a week (P22.10-B).
 *
 * <p><b>Budget.</b> All facts together take at most {@value #MAX_BYTES} UTF-8 bytes as rendered, which the application's estimator counts
 * as 1,200 tokens. The short facts are placed first, in that order; then how the author wants the moment told; then how the people speak
 * (P22.4, ADR 0075); then the descriptions of the place and of the people fill what is left. A fact that does not fit is left out and the
 * next one is tried, so long descriptions go first and never cost a name, a promise or a voice.
 *
 * <p><b>Numbers.</b> Prose may state every digit that occurs in a supplied fact. The hour is therefore told as a part of the day
 * and the budget never writes a count of what it left out: a stray number here would let the narrator state a wrong amount.
 */
final class SceneCard {
    /** Rendered size of all facts of one card: 1,200 tokens at the estimator's two bytes a token. */
    static final int MAX_BYTES = 2_400;
    /** Most people the card describes; everyone else present may still speak. */
    static final int MAX_PEOPLE = 4;
    /** Most promises. */
    static final int MAX_PROMISES = 4;
    /** Most quests. */
    static final int MAX_QUESTS = 4;
    /** How far ahead somebody speaks of what the calendar announces: a week. */
    static final long HORIZON = 7 * WorldClock.DAY;
    /** Most conditions, all told in one fact. */
    static final int MAX_CONDITIONS = 6;
    /** Longest description of a place or a person. */
    static final int MAX_DESCRIPTION = 400;
    /** Longest wording of a promise. */
    static final int MAX_TERMS = 300;
    /** Longest name, role or title. */
    static final int MAX_LABEL = 120;
    /** Longest text on how a person speaks; the compiler refuses a longer source, a translation is cut. */
    static final int MAX_MANNER = PackCompiler.CARD_TEXT_MAX;
    /** Longest list of words a person never uses. */
    static final int MAX_AVOID = PackCompiler.AVOID_TEXT_MAX;
    /** Longest sample line; a longer translation is left out, because half a line teaches the wrong rhythm. */
    static final int MAX_LINE = PackCompiler.VOICE_LINE_MAX;
    /** Most sample lines. */
    static final int MAX_LINES = 3;
    /** Suffix of the fact that says how the person named by the fact without it speaks. */
    static final String VOICE = ".voice";
    /** Suffix of the fact that says how the author wants the moment named by the fact without it told. */
    static final String BRIEF = ".brief";
    /** Suffix of the fact that describes what the fact without it names. */
    static final String ABOUT = ".about";
    private static final Pattern BLANKS = Pattern.compile("[\\s\\p{Cc}]+");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Pure functions only. */
    private SceneCard() {
    }

    /**
     * Public text and the language it is written in.
     *
     * @param value one line of text
     * @param locale its language, which is the source language of the pack where no translation exists
     */
    record Text(String value, SupportedLocale locale) {
        /** Require both parts. */
        Text {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(locale, "locale");
        }
    }

    /**
     * A person the player perceives here.
     *
     * @param actorId identity
     * @param name name shown to the player
     * @param role public role, or null
     * @param description public description, or null
     * @param voice how the person speaks, or null when the pack does not say
     * @param captive whether the person is held here, as anybody can see (P22.6-A)
     */
    record Person(UUID actorId, String name, Text role, Text description, Voice voice, boolean captive) {
        /** Somebody who lives their life, the shape used before P22.6. */
        Person(UUID actorId, String name, Text role, Text description, Voice voice) {
            this(actorId, name, role, description, voice, false);
        }
    }

    /**
     * How a person speaks (P22.4, ADR 0075).
     *
     * @param manner rhythm and choice of words
     * @param avoid words the person never uses, separated by commas, or null
     * @param address Italian form of address ({@code tu}, {@code lei} or {@code voi}), or null
     * @param lines sample lines, possibly none
     */
    record Voice(Text manner, Text avoid, String address, List<Text> lines) {
        /** Freeze the lines. */
        Voice {
            Objects.requireNonNull(manner, "manner");
            lines = List.copyOf(lines);
        }
    }

    /**
     * An open commitment between the player and somebody present.
     *
     * @param kind what was made
     * @param debtorId who owes it
     * @param debtor name of who owes it
     * @param creditorId who it is owed to
     * @param creditor name of who it is owed to
     * @param terms its wording
     * @param due world time it was due by, or null
     */
    record Promise(CommitmentKind kind, UUID debtorId, String debtor, UUID creditorId, String creditor, Text terms,
            Long due) {
    }

    /**
     * What is between the player and somebody present (P22.7-C).
     *
     * @param actorId the person
     * @param name name shown to the player
     * @param companion whether the person travels along
     * @param stage the author's name for what the bond has become, or null while no stage has begun
     * @param strained whether something stands between the two since then
     * @param romance what the two are or were to each other in love, or null (P22.7-D)
     * @param reserved whether the player wants it told with words and small gestures only
     */
    record Bond(UUID actorId, String name, boolean companion, Text stage, boolean strained, String romance, boolean reserved) {
        /** Without a romance, the shape used before P22.7-D. */
        Bond(UUID actorId, String name, boolean companion, Text stage, boolean strained) {
            this(actorId, name, companion, stage, strained, null, false);
        }
    }

    /** How far an authored moment has come. */
    enum Standing {
        /** It waits for the player's decision. */
        WAITS,
        /** It was told in this commit and asks nothing. */
        TOLD,
        /** The player decided with this commit. */
        DECIDED
    }

    /**
     * The authored moment the narration is about (P22.11-B).
     *
     * @param name what the player reads as its name
     * @param standing how far it has come
     * @param choices what the player can decide whatever happened before, in the author's order; empty once nothing is left to decide
     * @param brief how the author wants it told, which the player never reads, or null
     */
    record Authored(Text name, Standing standing, List<Text> choices, Text brief) {
        /** Freeze the choices. */
        Authored {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(standing, "standing");
            choices = List.copyOf(choices);
        }

        /** @return the same moment for somebody in the scene, who knows nothing of an author */
        Authored withoutBrief() {
            return new Authored(name, standing, choices, null);
        }
    }

    /**
     * Everything one card may state, already filtered for the player.
     *
     * @param locale language of the narration
     * @param player name of the player's character
     * @param worldSeconds world time
     * @param place public name of the place, or null when it has none
     * @param placeDescription its public description, or null
     * @param people people present, the ones that matter most first
     * @param promises open promises with people present, the most pressing first
     * @param bonds bonds with people present, in the order of the people
     * @param quests public titles of the quests under way
     * @param conditions public names of the player's conditions
     * @param calendar what the adventure calls the hour and the day (P22.10)
     * @param authored the authored moment that waits for the player or was just told, or null (P22.11-B)
     */
    record Scene(SupportedLocale locale, String player, long worldSeconds, Text place, Text placeDescription,
            List<Person> people, List<Promise> promises, List<Bond> bonds, List<Text> quests, List<Text> conditions,
            WorldCalendar calendar, Authored authored) {
        /** Without an authored moment, the shape used before P22.11-B. */
        Scene(SupportedLocale locale, String player, long worldSeconds, Text place, Text placeDescription, List<Person> people,
                List<Promise> promises, List<Bond> bonds, List<Text> quests, List<Text> conditions, WorldCalendar calendar) {
            this(locale, player, worldSeconds, place, placeDescription, people, promises, bonds, quests, conditions, calendar, null);
        }

        /** In an adventure without a calendar, the shape used before P22.10. */
        Scene(SupportedLocale locale, String player, long worldSeconds, Text place, Text placeDescription, List<Person> people,
                List<Promise> promises, List<Bond> bonds, List<Text> quests, List<Text> conditions) {
            this(locale, player, worldSeconds, place, placeDescription, people, promises, bonds, quests, conditions,
                    WorldCalendar.STANDARD);
        }

        /** Without bonds, the shape used before P22.7-C. */
        Scene(SupportedLocale locale, String player, long worldSeconds, Text place, Text placeDescription, List<Person> people,
                List<Promise> promises, List<Text> quests, List<Text> conditions) {
            this(locale, player, worldSeconds, place, placeDescription, people, promises, List.of(), quests, conditions);
        }

        /** Freeze the lists. */
        Scene {
            people = List.copyOf(people);
            promises = List.copyOf(promises);
            bonds = List.copyOf(bonds);
            quests = List.copyOf(quests);
            conditions = List.copyOf(conditions);
            Objects.requireNonNull(calendar, "calendar");
        }
    }

    /** One fact and, when there are any, how the person it names speaks, the description and the author's brief that may follow it. */
    private record Line(String id, String text, String voice, String about, String brief) {
        /** A fact without a brief. */
        Line(String id, String text, String voice, String about) {
            this(id, text, voice, about, null);
        }

        /** The text of one part, or null without it; the empty suffix is the fact itself. */
        String part(String suffix) {
            return switch (suffix) {
                case BRIEF -> brief;
                case VOICE -> voice;
                case ABOUT -> about;
                default -> text;
            };
        }
    }

    /** The parts of a line, the most important first; every line is placed in one part before the next part is tried. */
    private static final List<String> PARTS = List.of("", BRIEF, VOICE, ABOUT);

    /**
     * Word the card.
     *
     * @param scene what may be stated
     * @return the facts in the fixed order, within {@value #MAX_BYTES} bytes; identities start with {@code scene.}
     */
    static List<PublicFact> facts(Scene scene) {
        var lines = lines(scene);
        var kept = new HashSet<String>();
        int used = 0;
        for (String part : PARTS) {
            for (Line line : lines) {
                String text = line.part(part);
                if (text == null || !part.isEmpty() && !kept.contains(line.id())) {
                    continue;
                }
                int cost = cost(line.id() + part, text);
                if (used + cost <= MAX_BYTES) {
                    used += cost;
                    kept.add(line.id() + part);
                }
            }
        }
        var facts = new ArrayList<PublicFact>();
        for (Line line : lines) {
            for (String part : PARTS) {
                if (kept.contains(line.id() + part)) {
                    facts.add(new PublicFact(line.id() + part, line.part(part)));
                }
            }
        }
        return List.copyOf(facts);
    }

    /** Word every candidate in the fixed order. */
    private static List<Line> lines(Scene scene) {
        SupportedLocale locale = scene.locale();
        boolean it = locale == SupportedLocale.IT;
        var lines = new ArrayList<Line>();
        if (scene.place() != null) {
            lines.add(new Line("scene.place", (it ? "Luogo" : "Place") + labelled(scene.place(), locale), null,
                    about(it ? "Descrizione del luogo" : "About the place", scene.placeDescription(), locale)));
        }
        lines.add(new Line("scene.time", time(scene.calendar(), scene.worldSeconds(), locale), null, null));
        var authored = scene.authored();
        // The events already say that a moment was told or decided, so without a brief there is nothing to add to them.
        if (authored != null && (authored.standing() == Standing.WAITS || authored.brief() != null)) {
            lines.add(new Line("scene.moment", authored(authored, shorten(scene.player(), MAX_LABEL), locale), null, null,
                    authored.brief() == null ? null : (it ? "Come l'autore vuole che sia raccontata" : "How the author wants it told")
                            + foreign(authored.brief(), locale) + ": "
                            + closed(shorten(authored.brief().value(), PackCompiler.MOMENT_BRIEF_MAX))));
        }
        int index = 0;
        for (Person person : scene.people().stream().limit(MAX_PEOPLE).toList()) {
            // Somebody known by what they do is not introduced twice: "Present: Ferry keeper, Ferry keeper".
            String role = person.role() == null || person.role().value().equalsIgnoreCase(person.name()) ? ""
                    : ", " + shorten(person.role().value(), MAX_LABEL) + foreign(person.role(), locale);
            String name = shorten(person.name(), MAX_LABEL);
            lines.add(new Line("scene.person." + ++index, closed((it ? "Presente: " : "Present: ") + name + role
                    + (person.captive() ? it ? ", in prigionia" : ", held captive here" : "")),
                    voice(name, person.voice(), locale), about((it ? "Descrizione di " : "About ") + name, person.description(), locale)));
        }
        index = 0;
        for (Promise promise : scene.promises().stream().limit(MAX_PROMISES).toList()) {
            lines.add(new Line("scene.promise." + ++index, promise(promise, scene.calendar(), scene.worldSeconds(), locale), null,
                    null));
        }
        index = 0;
        for (Bond bond : scene.bonds().stream().limit(MAX_PEOPLE).toList()) {
            lines.add(new Line("scene.bond." + ++index, bond(bond, shorten(scene.player(), MAX_LABEL), locale), null, null));
        }
        index = 0;
        for (Text quest : scene.quests().stream().limit(MAX_QUESTS).toList()) {
            lines.add(new Line("scene.quest." + ++index, (it ? "Missione in corso" : "Quest under way")
                    + labelled(quest, locale), null, null));
        }
        if (!scene.conditions().isEmpty()) {
            lines.add(new Line("scene.conditions", closed((it ? "Condizioni di " : "Conditions of ")
                    + shorten(scene.player(), MAX_LABEL) + ": " + scene.conditions().stream().limit(MAX_CONDITIONS)
                            .map(condition -> shorten(condition.value(), MAX_LABEL) + foreign(condition, locale))
                            .collect(Collectors.joining(", "))), null, null));
        }
        scene.calendar().ahead(scene.worldSeconds()).stream().filter(event -> event.at() - scene.worldSeconds() <= HORIZON).findFirst()
                .ifPresent(event -> lines.add(new Line("scene.coming", (it ? "Tutti sanno che cosa arriva il giorno "
                        : "Everybody knows what comes on day ") + day(scene.calendar(), event.at(), locale) + ": "
                        + closed(called(event.name(), locale)), null, null)));
        return lines;
    }

    /** The authored moment and what is left to decide in it. */
    private static String authored(Authored authored, String player, SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        String name = "\"" + shorten(authored.name().value(), MAX_LABEL) + "\"" + foreign(authored.name(), locale);
        return switch (authored.standing()) {
            case WAITS -> (it ? "La scena " + name + " aspetta una decisione di " + player + "."
                    : "The scene " + name + " waits for " + player + " to decide.")
                    + (authored.choices().isEmpty() ? "" : (it ? " Le scelte: " : " The choices: ") + authored.choices().stream()
                            .map(choice -> "\"" + shorten(choice.value(), MAX_LABEL) + "\"" + foreign(choice, locale))
                            .collect(Collectors.joining("; ")) + ".");
            case TOLD -> it ? "Nella scena " + name + " " + player + " non ha niente da decidere."
                    : "The scene " + name + " leaves " + player + " nothing to decide.";
            case DECIDED -> it ? "La scena " + name + " è finita con la decisione di " + player + "."
                    : "The scene " + name + " is over with the decision of " + player + ".";
        };
    }

    /**
     * How a person speaks. Words never used and sample lines are told only in the language of the narration: in another one they
     * would be copied, or say nothing about the words to avoid.
     */
    private static String voice(String name, Voice voice, SupportedLocale locale) {
        if (voice == null) {
            return null;
        }
        boolean it = locale == SupportedLocale.IT;
        var told = new StringBuilder(it ? "Voce di " : "Voice of ").append(name).append(foreign(voice.manner(), locale))
                .append(": ").append(closed(shorten(voice.manner().value(), MAX_MANNER)));
        if (voice.avoid() != null && voice.avoid().locale() == locale) {
            told.append(it ? " Non dice mai: " : " Never says: ").append(closed(shorten(voice.avoid().value(), MAX_AVOID)));
        }
        if (it && voice.address() != null) {
            told.append(" Dà del ").append(voice.address().equals("lei") ? "Lei" : voice.address()).append('.');
        }
        String lines = voice.lines().stream().filter(line -> line.locale() == locale && line.value().length() <= MAX_LINE)
                .limit(MAX_LINES).map(line -> "“" + line.value() + "”").collect(Collectors.joining(" "));
        return lines.isEmpty() ? told.toString() : told.append(it ? " Parla così: " : " Talks like this: ").append(lines).toString();
    }

    /** What is between the player and one person. */
    private static String bond(Bond bond, String player, SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        String name = shorten(bond.name(), MAX_LABEL);
        String told = bond.stage() == null ? "" : (it ? "Tra " + player + " e " + name : "Between " + player + " and " + name)
                + labelled(bond.stage(), locale) + (!bond.strained() ? "" : it ? " Ora qualcosa si è messo di mezzo."
                        : " Now something stands between them.");
        String along = !bond.companion() ? "" : it ? name + " è in viaggio con " + player + "."
                : name + " travels with " + player + ".";
        return Stream.of(told, romance(bond, name, player, it), along).filter(part -> !part.isEmpty()).collect(Collectors.joining(" "));
    }

    /** What the two are or were to each other in love (P22.7-D), or nothing. */
    private static String romance(Bond bond, String name, String player, boolean it) {
        String told = switch (bond.romance()) {
            case null -> "";
            case "interested" -> it ? player + " e " + name + " si piacciono e se lo sono detto."
                    : player + " and " + name + " like each other and have said so.";
            case "courting" -> it ? player + " e " + name + " si frequentano." : player + " and " + name + " are courting.";
            case "together" -> it ? player + " e " + name + " stanno insieme." : player + " and " + name + " are a couple.";
            case "committed" -> it ? "Tra " + player + " e " + name + " c'è la promessa di una vita insieme."
                    : player + " and " + name + " have promised each other a life together.";
            case "ended" -> it ? "La storia d'amore tra " + player + " e " + name + " è finita per scelta di " + player + "."
                    : "The romance between " + player + " and " + name + " is over, as " + player + " chose.";
            case "left" -> it ? "La storia d'amore tra " + player + " e " + name + " è finita per scelta di " + name + "."
                    : "The romance between " + player + " and " + name + " is over, as " + name + " chose.";
            default -> throw new IllegalArgumentException("unknown standing of a romance");
        };
        return !bond.reserved() || told.isEmpty() ? told : told + (it ? " Tono: solo parole e piccoli gesti."
                : " Tone: words and small gestures only.");
    }

    /**
     * The day as a number and the hour as a part of the day, in the adventure's own words where it has them, with the date when it counts
     * one; see the class description for why no hour is told.
     */
    private static String time(WorldCalendar calendar, long worldSeconds, SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        var date = calendar.date(worldSeconds);
        return (it ? "Tempo del mondo: giorno " : "World time: day ") + day(calendar, worldSeconds, locale) + ", "
                + called(calendar.part(worldSeconds).name(), locale) + (date == null ? "" : ", " + date.day() + " "
                        + called(date.month().name(), locale) + (date.year() == null ? "" : " " + date.year())) + ".";
    }

    /** The number of a day, with the day of the week when the adventure has one. */
    private static String day(WorldCalendar calendar, long worldSeconds, SupportedLocale locale) {
        var weekday = calendar.weekday(worldSeconds);
        return WorldClock.read(worldSeconds).day() + (weekday == null ? "" : ", " + called(weekday.name(), locale));
    }

    /** A name of the calendar in the language of the narration, or marked as being in another one. */
    private static String called(WorldCalendar.Name name, SupportedLocale locale) {
        var word = name.in(locale.tag());
        String text = line(word.text());
        return text == null ? "?" : text + foreign(new Text(text, SupportedLocale.fromTag(word.locale())), locale);
    }

    /** One commitment with its exact wording; the due time is told by day, and as passed once it is over. */
    private static String promise(Promise promise, WorldCalendar calendar, long worldSeconds, SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        String debtor = shorten(promise.debtor(), MAX_LABEL);
        String creditor = shorten(promise.creditor(), MAX_LABEL);
        String made = switch (promise.kind()) {
            case PROMISE -> it ? "Promessa aperta di " + debtor + " a " + creditor
                    : "Open promise of " + debtor + " to " + creditor;
            case OBLIGATION -> it ? "Obbligo aperto di " + debtor + " verso " + creditor
                    : "Open obligation of " + debtor + " to " + creditor;
            case AGREEMENT -> it ? "Accordo aperto tra " + debtor + " e " + creditor
                    : "Open agreement between " + debtor + " and " + creditor;
        };
        String due = promise.due() == null ? "" : worldSeconds > promise.due()
                ? it ? " Il termine è passato." : " Its time has passed."
                : (it ? " Il termine è il giorno " : " It is due by day ") + day(calendar, promise.due(), locale) + ".";
        return made + foreign(promise.terms(), locale) + ": \"" + shorten(promise.terms().value(), MAX_TERMS) + "\"." + due;
    }

    /** {@code (language): text.} after a label. */
    private static String labelled(Text text, SupportedLocale locale) {
        return foreign(text, locale) + ": " + closed(shorten(text.value(), MAX_LABEL));
    }

    /** A description after its label, or null without one. */
    private static String about(String label, Text text, SupportedLocale locale) {
        return text == null ? null : label + foreign(text, locale) + ": " + closed(excerpt(text.value()));
    }

    /** Names the language of a text that is not in the language of the narration, so its words are not copied. */
    static String foreign(Text text, SupportedLocale locale) {
        if (text.locale() == locale) {
            return "";
        }
        return locale == SupportedLocale.IT ? " (testo in inglese)" : " (text in Italian)";
    }

    /**
     * Make a stored or authored text one plain line.
     *
     * @param text any text, or null
     * @return the text with every run of blanks and control characters as one space, or null when nothing readable is left
     */
    static String line(String text) {
        if (text == null) {
            return null;
        }
        String plain = BLANKS.matcher(text).replaceAll(" ").strip();
        // A lone half of a surrogate pair cannot be sent; the text is treated as missing.
        return plain.isEmpty() || plain.codePoints().anyMatch(point -> point >= 0xD800 && point <= 0xDFFF) ? null : plain;
    }

    /**
     * The start of a description, ended at the last whole sentence that fits, or cut like {@link #shorten} without one.
     *
     * @param text one line
     * @return at most {@value #MAX_DESCRIPTION} characters
     */
    static String excerpt(String text) {
        if (text.length() <= MAX_DESCRIPTION) {
            return text;
        }
        for (int end = MAX_DESCRIPTION; end > MAX_DESCRIPTION / 2; end--) {
            if (text.charAt(end) == ' ' && ".!?".indexOf(text.charAt(end - 1)) >= 0) {
                return text.substring(0, end);
            }
        }
        return shorten(text, MAX_DESCRIPTION);
    }

    /**
     * Cut a text at a word and mark the cut, so a missing condition of a promise is never mistaken for its end.
     *
     * @param text one line
     * @param max most characters of the result
     * @return the text, or its start followed by an ellipsis
     */
    static String shorten(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int space = text.lastIndexOf(' ', max - 1);
        int end = space > max / 2 ? space : Character.isHighSurrogate(text.charAt(max - 2)) ? max - 2 : max - 1;
        return text.substring(0, end) + "…";
    }

    /** End a statement with a full stop unless it already ends a sentence. */
    private static String closed(String text) {
        return ".!?…".indexOf(text.charAt(text.length() - 1)) >= 0 ? text : text + ".";
    }

    /** Rendered size of one fact, with the comma that separates it from the next. */
    static int cost(String id, String text) {
        var entry = new LinkedHashMap<String, Object>();
        entry.put("id", id);
        entry.put("text", text);
        return JSON.writeValueAsBytes(entry).length + 1;
    }
}
