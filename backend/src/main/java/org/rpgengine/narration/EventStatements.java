package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.WorldClock;
import tools.jackson.databind.JsonNode;

/**
 * Deterministic selected-locale statements of the public events written by the local resolver
 * (P07.4, event version 1). A statement is the trusted, mechanical wording of what the event
 * established; the narrator may reword it but must cite it, and every number it contains becomes a
 * number the narration may state (docs/21 section 14, grounding rule).
 *
 * <p>Only the closed vocabulary below is narratable. An unknown event type or version, a payload
 * missing a required field, an actor without a known display name, or a statement longer than
 * {@link PublicFact#MAX_TEXT} yields an empty result, and the caller falls back to the
 * deterministic receipt instead of guessing. Statements use the canonical location, ability and
 * resource identifiers, exactly as the player-safe receipt does, until packs supply public display
 * names for them. The Italian wording avoids gendered participles because character gender is not
 * modelled; it still needs the independent human review that every Italian message receives.
 */
public final class EventStatements {
    /** The only event payload version these statements understand. */
    static final int VERSION = 1;
    /** Prefix of a learned recipe's frozen ability ID (P15.4-B, {@code commands.LearnedRecipes.ABILITY_PREFIX}). */
    static final String RECIPE_PREFIX = "#recipe:";

    /** Static helpers only. */
    private EventStatements() {
    }

    /**
     * State what became of somebody without the author's words, for a reader who knows that those were corrected since.
     *
     * @param locale selected narrative locale
     * @param payload stored payload of a {@code LIFE_CHANGED} event
     * @param names what the audience calls the campaign actors
     * @return the statement, or empty when it cannot be stated faithfully
     */
    public static Optional<String> life(SupportedLocale locale, JsonNode payload, Map<UUID, String> names) {
        String person = name(payload, "subjectActorId", names);
        return person == null ? Optional.empty() : Optional.ofNullable(lifeChange(locale == SupportedLocale.IT, token(payload, "before"),
                token(payload, "after"), person));
    }

    /**
     * State one public event.
     *
     * @param locale selected narrative locale
     * @param type stored event type
     * @param version stored event version
     * @param payload stored event payload
     * @param names what the audience calls the campaign actors the payload may reference
     * @return the statement, or empty when the event cannot be stated faithfully
     */
    public static Optional<String> state(SupportedLocale locale, String type, int version, JsonNode payload,
            Map<UUID, String> names) {
        if (version != VERSION || !payload.isObject()) {
            return Optional.empty();
        }
        boolean it = locale == SupportedLocale.IT;
        String text = switch (type) {
            case "ACTOR_MOVED" -> {
                String actor = name(payload, "actorId", names);
                String from = token(payload, "from");
                String to = token(payload, "to");
                Long seconds = number(payload, "seconds");
                // The duration is stated only when the link took time; older events carry none.
                String trip = seconds == null || seconds == 0 ? "" : it ? " Il viaggio dura " + span(true, seconds) + "."
                        : " The trip takes " + span(false, seconds) + ".";
                if (payload.has("cause")) {
                    // P22.12-D: nobody walked there. The time is told with the defeat.
                    yield actor == null || from == null || to == null || !"defeat".equals(token(payload, "cause")) ? null
                            : it ? "Dopo lo scontro perso " + actor + " si ritrova altrove: da " + from + " a " + to + "."
                            : "After the lost fight " + actor + " is somewhere else: from " + from + " to " + to + ".";
                }
                yield actor == null || from == null || to == null ? null
                        : it ? "Spostamento di " + actor + ": da " + from + " a " + to + "." + trip
                        : actor + " moved from " + from + " to " + to + "." + trip;
            }
            case "TIME_PASSED" -> {
                Long seconds = number(payload, "seconds");
                yield seconds == null ? null
                        : it ? "Attesa: trascorrono " + seconds + " secondi." : "Waiting: " + seconds + " seconds pass.";
            }
            case "REST_COMPLETED", "REST_INTERRUPTED" -> {
                String actor = name(payload, "actorId", names);
                String policy = token(payload, "restId");
                Long seconds = number(payload, "seconds");
                boolean cut = type.equals("REST_INTERRUPTED");
                yield actor == null || policy == null || seconds == null ? null
                        : it ? actor + (cut ? " interrompe il riposo " : " completa il riposo ") + policy + " dopo "
                                + span(true, seconds) + "."
                        : actor + (cut ? " is interrupted during the rest " : " completes the rest ") + policy
                                + " after " + span(false, seconds) + ".";
            }
            case "ACTIVITY_DONE" -> {
                // P22.10-C: the author's name for it and, where there are any, the author's words on what the character does. An attempt
                // (P22.12-A) also says how it went, with the author's words for it and without a figure.
                String actor = name(payload, "actorId", names);
                String activity = token(payload, "name");
                Long seconds = number(payload, "seconds");
                String words = payload.has("statement") ? token(payload, "statement") : "";
                String result = payload.has("attempt") ? token(payload, "result") : "";
                boolean success = payload.path("attempt").path("success").asBoolean(false);
                if (actor == null || activity == null || seconds == null || words == null || result == null
                        || payload.has("attempt") && !payload.path("attempt").path("success").isBoolean()) {
                    yield null;
                }
                yield it ? actor + " si dedica per " + span(true, seconds) + " a questa attività: \"" + activity + "\"."
                                + (words.isEmpty() ? "" : " Nel dettaglio: \"" + words + "\"")
                                + (result.isEmpty() ? "" : (success ? " Il tentativo riesce: \"" : " Il tentativo non riesce: \"")
                                        + result + "\"")
                        : actor + " spends " + span(false, seconds) + " on this activity: \"" + activity + "\"."
                                + (words.isEmpty() ? "" : " In detail: \"" + words + "\"")
                                + (result.isEmpty() ? "" : (success ? " The attempt succeeds: \"" : " The attempt does not succeed: \"")
                                        + result + "\"");
            }
            case "MOMENT_BEGAN" -> {
                // P22.11: the author's words open the scene, and only the player decides in it.
                String actor = name(payload, "actorId", names);
                String moment = token(payload, "name");
                String words = token(payload, "statement");
                yield actor == null || moment == null || words == null || !payload.path("open").isBoolean() ? null
                        : it ? "Comincia la scena \"" + moment + "\": \"" + words + "\""
                                + (payload.path("open").asBoolean() ? " Ora tocca a " + actor + " decidere." : "")
                        : "The scene \"" + moment + "\" begins: \"" + words + "\""
                                + (payload.path("open").asBoolean() ? " It is now up to " + actor + " to decide." : "");
            }
            case "MOMENT_ENDED" -> {
                String actor = name(payload, "actorId", names);
                String moment = token(payload, "name");
                String choice = payload.has("choice") ? token(payload, "choice") : "";
                String words = payload.has("statement") ? token(payload, "statement") : "";
                if (actor == null || moment == null || choice == null || words == null) {
                    yield null;
                }
                String end = choice.isEmpty()
                        ? it ? "La scena \"" + moment + "\" passa senza una decisione di " + actor + "."
                        : "The scene \"" + moment + "\" passes without a decision of " + actor + "."
                        : it ? "Nella scena \"" + moment + "\" " + actor + " decide così: \"" + choice + "\"."
                        : "In the scene \"" + moment + "\" " + actor + " decides: \"" + choice + "\".";
                yield end + (words.isEmpty() ? "" : (it ? " Ne segue: \"" : " What follows: \"") + words + "\"");
            }
            case "ENDING_REACHED" -> {
                // P22.11-C: the epilogue in the author's words. The campaign goes on, so nobody is told that it is over.
                String moment = token(payload, "name");
                String words = token(payload, "statement");
                yield moment == null || words == null ? null
                        : (it ? "La storia arriva al finale \"" : "The story reaches the ending \"") + moment + "\": \"" + words + "\"";
            }
            case "DEFEAT_SUFFERED" -> {
                // P22.12-D: how a lost fight goes on, in the author's words.
                String actor = name(payload, "actorId", names);
                String words = token(payload, "statement");
                Long seconds = number(payload, "seconds");
                boolean carried = payload.has("byActorId");
                String by = name(payload, "byActorId", names);
                yield actor == null || words == null || seconds == null || carried && by == null ? null
                        : it ? "Lo scontro è perso per " + actor + "." + (carried ? " " + by + " porta " + actor + " via da lì." : "")
                                + " Ecco che cosa ne segue: \"" + words + "\""
                                + (seconds == 0 ? "" : " Tempo trascorso: " + span(true, seconds) + ".")
                        : "The fight is lost for " + actor + "." + (carried ? " " + by + " carries " + actor + " away from there." : "")
                                + " This is what follows: \"" + words + "\""
                                + (seconds == 0 ? "" : " Time passed: " + span(false, seconds) + ".");
            }
            case "ITEM_TAKEN" -> {
                String actor = name(payload, "actorId", names);
                String item = token(payload, "definitionId");
                Long quantity = number(payload, "quantity");
                yield actor == null || item == null || quantity == null ? null
                        : it ? actor + " perde " + quantity + " × " + item + "." : actor + " loses " + quantity + " × " + item + ".";
            }
            case "ITEM_SPENT" -> {
                String actor = name(payload, "actorId", names);
                String item = token(payload, "definitionId");
                Long quantity = number(payload, "quantity");
                yield actor == null || item == null || quantity == null ? null
                        : it ? actor + " consuma " + quantity + " × " + item + "." : actor + " uses up " + quantity + " × " + item + ".";
            }
            case "RESOURCE_RECOVERED" -> {
                String actor = name(payload, "actorId", names);
                String resource = token(payload, "resourceKey");
                Long amount = number(payload, "amount");
                Long before = number(payload, "before");
                Long after = number(payload, "after");
                yield actor == null || resource == null || amount == null || before == null || after == null ? null
                        : it ? actor + " recupera " + amount + " di " + resource + " (da " + before + " a " + after + ")."
                        : actor + " recovers " + amount + " " + resource + " (from " + before + " to " + after + ").";
            }
            case "CONDITION_REMOVED" -> {
                String actor = name(payload, "actorId", names);
                String condition = token(payload, "conditionId");
                yield actor == null || condition == null ? null
                        : it ? actor + " non è più soggetto a " + condition + "." : actor + " is no longer " + condition + ".";
            }
            case "SPEECH_DELIVERED" -> {
                String speaker = name(payload, "speakerActorId", names);
                String recipient = name(payload, "recipientActorId", names);
                String words = payload.path("text").isString() ? payload.path("text").asString() : null;
                yield speaker == null || recipient == null || words == null || words.isBlank() ? null
                        : it ? speaker + " dice a " + recipient + ": \"" + words + "\""
                        : speaker + " says to " + recipient + ": \"" + words + "\"";
            }
            case "NAME_LEARNED" -> {
                // P22.4-B: the only statement with both; from this commit on the player calls the person by name. Since P22.5-B.2
                // somebody else may be the one who says it.
                String actor = name(payload, "actorId", names);
                String knownAs = token(payload, "knownAs");
                String learned = token(payload, "name");
                boolean told = payload.has("informantActorId");
                String informant = name(payload, "informantActorId", names);
                yield actor == null || knownAs == null || learned == null || told && informant == null ? null
                        : told ? it ? informant + " dice a " + actor + " che " + knownAs + " si chiama " + learned + "."
                                : informant + " tells " + actor + " that " + knownAs + " is called " + learned + "."
                        : it ? actor + " scopre che " + knownAs + " si chiama " + learned + "."
                        : actor + " learns that " + knownAs + " is called " + learned + ".";
            }
            case "FACT_LEARNED" -> {
                // P22.5-A: the author's words, in the language the campaign had when they were told. Nobody tells what the character
                // found out by an activity (P22.12-C).
                String actor = name(payload, "actorId", names);
                boolean told = payload.has("informantActorId");
                String informant = name(payload, "informantActorId", names);
                String fact = token(payload, "statement");
                yield actor == null || told && informant == null || fact == null ? null
                        : !told ? actor + (it ? " scopre: \"" : " finds out: \"") + fact + "\""
                        : it ? informant + " dice a " + actor + ": \"" + fact + "\""
                        : informant + " tells " + actor + ": \"" + fact + "\"";
            }
            case "RUMOR_HEARD" -> {
                // P22.5-B: the author's words again, told by somebody who only heard them. Whether they are true is not in the event.
                String actor = name(payload, "actorId", names);
                String informant = name(payload, "informantActorId", names);
                String rumor = token(payload, "statement");
                yield actor == null || informant == null || rumor == null ? null
                        : it ? informant + " riporta a " + actor + " una voce: \"" + rumor + "\""
                        : informant + " passes on a rumor to " + actor + ": \"" + rumor + "\"";
            }
            case "LIFE_CHANGED" -> {
                // P22.6-A: what became of somebody before the player's eyes, first as the rule has it, then in the author's words.
                String person = name(payload, "subjectActorId", names);
                String words = token(payload, "statement");
                String change = person == null ? null : lifeChange(it, token(payload, "before"), token(payload, "after"), person);
                yield change == null || words == null ? null : change + (it ? " Ecco che cosa succede: \"" : " This is what happens: \"")
                        + words + "\"";
            }
            case "DATED_EVENT" -> {
                // P22.10-B: the author's words and the moment it happened, which a long wait may have left behind.
                String happened = token(payload, "name");
                String when = moment(it, number(payload, "at"));
                String place = payload.has("placeId") ? token(payload, "placeId") : "";
                String words = payload.has("statement") ? token(payload, "statement") : "";
                yield happened == null || when == null || place == null || words == null ? null
                        : "\"" + happened + "\"" + (it ? " accade " + when + (place.isEmpty() ? "" : " (luogo: " + place + ")") + "."
                                + (words.isEmpty() ? "" : " Nel dettaglio: \"" + words + "\"")
                        : " happens at " + when + (place.isEmpty() ? "" : " (place: " + place + ")") + "."
                                + (words.isEmpty() ? "" : " In detail: \"" + words + "\""));
            }
            case "PROMISE_MADE" -> {
                // P22.5-C: the words are in the speech event of the same command.
                String debtor = name(payload, "debtorActorId", names);
                String creditor = name(payload, "creditorActorId", names);
                if ("meeting".equals(token(payload, "basis"))) {
                    // P22.10-D: nobody has said these words; they are the place and the time.
                    String terms = token(payload, "statement");
                    yield debtor == null || creditor == null || terms == null ? null
                            : (it ? creditor + " accetta di incontrare " + debtor : creditor + " agrees to meet " + debtor)
                                    + ": \"" + terms + "\"";
                }
                boolean timed = payload.has("dueWorldTime");
                String due = timed ? moment(it, number(payload, "dueWorldTime")) : "";
                if ("debt".equals(token(payload, "basis"))) {
                    // P22.12-D2: a lost fight leaves it, and nobody has said it either.
                    String terms = token(payload, "statement");
                    yield debtor == null || creditor == null || terms == null || due == null || !timed ? null
                            : (it ? debtor + " ora deve a " + creditor + ", entro " + due
                                    : debtor + " now owes " + creditor + ", by " + due) + ": \"" + terms + "\"";
                }
                yield debtor == null || creditor == null || due == null ? null
                        : it ? "Le parole di " + debtor + " sono una promessa a " + creditor + "."
                                + (timed ? " Il termine è " + due + "." : "")
                        : "The words of " + debtor + " are a promise to " + creditor + "." + (timed ? " It is due by " + due + "." : "");
            }
            case "MEETING_DECLINED" -> {
                String actor = name(payload, "actorId", names);
                String person = name(payload, "counterpartyActorId", names);
                String terms = token(payload, "statement");
                yield actor == null || person == null || terms == null ? null
                        : (it ? person + " non accetta di incontrare " + actor : person + " does not agree to meet " + actor)
                                + ": \"" + terms + "\"";
            }
            case "CONTEST_STEP" -> contest(it, payload, names);
            case "PROMISE_KEPT", "PROMISE_BROKEN", "PROMISE_RELEASED" -> {
                String debtor = name(payload, "debtorActorId", names);
                String creditor = name(payload, "creditorActorId", names);
                String words = token(payload, "statement");
                String end = debtor == null || creditor == null ? null : promiseEnd(it, type, payload, debtor, creditor);
                yield end == null || words == null ? null : end + ": \"" + words + "\"";
            }
            case "ABILITY_USED" -> {
                String actor = name(payload, "actorId", names);
                String ability = token(payload, "abilityId");
                List<String> targets = names(payload.path("targetActorIds"), names);
                if (actor == null || ability == null || targets == null) {
                    yield null;
                }
                String on = targets.isEmpty() ? "" : (it ? " su " : " on ") + String.join(", ", targets);
                yield it ? actor + " usa l'abilità " + ability + on + "." : actor + " uses the ability " + ability + on + ".";
            }
            case "RECIPE_LEARNED" -> {
                // P15.4-B: the recipe ID and the draft's label are the player's wording, so only the version is stated.
                String actor = name(payload, "actorId", names);
                Long recipeVersion = number(payload, "version");
                yield actor == null || recipeVersion == null ? null
                        : it ? actor + " apprende una ricetta (versione " + recipeVersion + ")."
                        : actor + " learns a recipe (version " + recipeVersion + ").";
            }
            case "EXPERIENCE_GAINED" -> {
                // P13.6-C: what a settled fight or an ended quest was worth, as the engine recorded it.
                String actor = name(payload, "actorId", names);
                Long gained = number(payload, "amount");
                Long total = number(payload, "total");
                yield actor == null || gained == null || total == null ? null
                        : it ? actor + " ottiene " + gained + " punti esperienza (totale " + total + ")."
                        : actor + " gains " + gained + " experience points (total " + total + ").";
            }
            case "LEVEL_GAINED" -> {
                String actor = name(payload, "actorId", names);
                Long level = number(payload, "level");
                yield actor == null || level == null ? null
                        : it ? actor + " raggiunge il livello " + level + "."
                        : actor + " reaches level " + level + ".";
            }
            case "CHARACTER_ADVANCED" -> {
                // P13.6-D: the one choice the player spent points on; an ability is learned, anything else goes up a step.
                String actor = name(payload, "actorId", names);
                String choice = token(payload, "id");
                String kind = token(payload, "kind");
                Long from = number(payload, "from");
                Long to = number(payload, "to");
                if (actor == null || choice == null || kind == null || from == null || to == null) {
                    yield null;
                }
                yield kind.equals("ABILITY") ? it ? actor + " impara " + choice + "." : actor + " learns " + choice + "."
                        : it ? actor + " migliora " + choice + " da " + from + " a " + to + "."
                        : actor + " improves " + choice + " from " + from + " to " + to + ".";
            }
            case "RESOURCE_SPENT" -> {
                String actor = name(payload, "actorId", names);
                String resource = token(payload, "resourceKey");
                Long amount = number(payload, "amount");
                Long before = number(payload, "before");
                Long after = number(payload, "after");
                yield actor == null || resource == null || amount == null || before == null || after == null ? null
                        : it ? "Costo per " + actor + ": " + amount + " di " + resource + " (da " + before + " a " + after + ")."
                        : actor + " spends " + amount + " " + resource + " (from " + before + " to " + after + ").";
            }
            case "EFFECT_RESOLVED" -> effect(it, payload, names);
            case "ITEM_USED" -> {
                String actor = name(payload, "actorId", names);
                String item = token(payload, "definitionId");
                List<String> targets = names(payload.path("targetActorIds"), names);
                if (actor == null || item == null || targets == null) {
                    yield null;
                }
                String on = targets.isEmpty() ? "" : (it ? " su " : " on ") + String.join(", ", targets);
                yield it ? actor + " usa " + item + on + "." : actor + " uses " + item + on + ".";
            }
            case "ITEM_CREATED" -> {
                String actor = name(payload, "recipientActorId", names);
                String item = token(payload, "definitionId");
                Long quantity = number(payload, "quantity");
                yield actor == null || item == null || quantity == null ? null
                        : it ? actor + " ottiene " + quantity + " × " + item + "."
                        : actor + " obtains " + quantity + " × " + item + ".";
            }
            case "ITEM_TRANSFERRED" -> {
                String from = name(payload, "fromActorId", names);
                String to = name(payload, "toActorId", names);
                String item = token(payload, "definitionId");
                Long quantity = number(payload, "quantity");
                // P22.7-B: the person has a taste for it, which the player sees now.
                String taste = !payload.has("reception") ? "" : switch (payload.path("reception").asString("")) {
                    case "loved" -> it ? " " + to + " adora questo dono." : " " + to + " loves this gift.";
                    case "liked" -> it ? " " + to + " gradisce questo dono." : " " + to + " likes this gift.";
                    case "disliked" -> it ? " " + to + " non gradisce questo dono." : " " + to + " does not like this gift.";
                    default -> null;
                };
                yield from == null || to == null || item == null || quantity == null || taste == null ? null
                        : (it ? from + " dà " + quantity + " × " + item + " a " + to + "."
                        : from + " gives " + quantity + " × " + item + " to " + to + ".") + taste;
            }
            case "GIFT_DECLINED" -> {
                String from = name(payload, "fromActorId", names);
                String to = name(payload, "toActorId", names);
                String item = token(payload, "definitionId");
                Long quantity = number(payload, "quantity");
                yield from == null || to == null || item == null || quantity == null ? null
                        : it ? from + " offre " + quantity + " × " + item + " a " + to + ", che non accetta questo dono."
                        : from + " offers " + quantity + " × " + item + " to " + to + ", who does not accept this gift.";
            }
            case "BOND_DEEPENED" -> {
                // P22.7-B: the author's name for the stage, in the language the campaign had when it began.
                String actor = name(payload, "actorId", names);
                String person = name(payload, "counterpartyActorId", names);
                String stage = token(payload, "name");
                yield actor == null || person == null || stage == null ? null
                        : it ? "Il legame tra " + person + " e " + actor + " si fa più profondo: \"" + stage + "\"."
                        : "The bond between " + person + " and " + actor + " grows deeper: \"" + stage + "\".";
            }
            case "ROMANCE_ANSWERED" -> {
                // P22.7-D: the question and the answer in one sentence, so neither is told without the other.
                String actor = name(payload, "actorId", names);
                String person = name(payload, "counterpartyActorId", names);
                yield actor == null || person == null ? null : romance(it, payload, actor, person);
            }
            case "ROMANCE_ENDED" -> {
                String actor = name(payload, "actorId", names);
                String person = name(payload, "counterpartyActorId", names);
                yield actor == null || person == null ? null
                        : it ? actor + " fa un passo indietro: la storia d'amore con " + person + " è finita."
                        : actor + " steps back: the romance with " + person + " is over.";
            }
            case "ITEM_TRADED" -> {
                String actor = name(payload, "actorId", names);
                String counterparty = name(payload, "counterpartyActorId", names);
                String offered = lines(payload.path("offered"));
                String requested = lines(payload.path("requested"));
                yield actor == null || counterparty == null || offered == null || requested == null ? null
                        : it ? actor + " scambia con " + counterparty + ": offre " + offered + ", riceve " + requested + "."
                        : actor + " trades with " + counterparty + ": gives " + offered + ", receives " + requested + ".";
            }
            case "ITEM_EQUIPPED", "ITEM_UNEQUIPPED" -> {
                String actor = name(payload, "actorId", names);
                String item = token(payload, "definitionId");
                String slot = token(payload, "slot");
                boolean worn = type.equals("ITEM_EQUIPPED");
                yield actor == null || item == null || slot == null ? null
                        : it ? actor + (worn ? " indossa " : " rimuove ") + item + " (" + slot + ")."
                        : actor + (worn ? " equips " : " unequips ") + item + " (" + slot + ").";
            }
            case "QUEST_AVAILABLE" -> {
                String quest = token(payload, "questId");
                yield quest == null ? null : it ? "Missione disponibile: " + quest + "." : "Quest available: " + quest + ".";
            }
            case "QUEST_ACCEPTED", "QUEST_SUSPENDED", "QUEST_RESUMED" -> {
                String actor = name(payload, "actorId", names);
                String quest = token(payload, "questId");
                yield actor == null || quest == null ? null : switch (type) {
                    case "QUEST_ACCEPTED" -> it ? actor + " accetta la missione " + quest + "."
                            : actor + " accepts the quest " + quest + ".";
                    case "QUEST_SUSPENDED" -> it ? actor + " mette da parte la missione " + quest + "."
                            : actor + " sets the quest " + quest + " aside.";
                    default -> it ? actor + " riprende la missione " + quest + "."
                            : actor + " resumes the quest " + quest + ".";
                };
            }
            case "ENCOUNTER_STARTED" -> {
                // P11.1: entry freezes the fight; an opening strike is declared here and resolved later, once.
                String actor = name(payload, "actorId", names);
                String encounter = token(payload, "templateId");
                String zone = token(payload, "zone");
                String strike = payload.has("openingStrike") ? token(payload, "openingStrike") : "";
                yield actor == null || encounter == null || zone == null || strike == null ? null
                        : it ? "Inizia il combattimento " + encounter + ": " + actor + " si trova nella zona " + zone + "."
                                + (strike.isEmpty() ? "" : " Attacco d'apertura dichiarato contro " + strike + ".")
                        : "Combat " + encounter + " begins: " + actor + " stands in zone " + zone + "."
                                + (strike.isEmpty() ? "" : " Opening strike declared against " + strike + ".");
            }
            case "INITIATIVE_ROLLED" -> {
                // P11.2: the stored order, highest first; participant IDs stand for template participants.
                var parts = new ArrayList<String>();
                for (JsonNode line : payload.path("order")) {
                    String participant = token(line, "participantId");
                    Long total = number(line, "total");
                    if (participant == null || total == null) {
                        parts = null;
                        break;
                    }
                    parts.add(participant + " " + total);
                }
                yield parts == null || parts.isEmpty() ? null
                        : (it ? "Iniziativa tirata: " : "Initiative is rolled: ") + String.join(", ", parts) + ".";
            }
            case "ROUND_STARTED" -> {
                Long round = number(payload, "round");
                yield round == null ? null : it ? "Inizia il round " + round + "." : "Round " + round + " begins.";
            }
            case "ROUND_ENDED" -> {
                Long round = number(payload, "round");
                Long seconds = number(payload, "seconds");
                yield round == null || seconds == null ? null
                        : it ? "Il round " + round + " termina: trascorrono " + seconds + " secondi."
                        : "Round " + round + " ends: " + seconds + " seconds pass.";
            }
            case "ACTIVATION_STARTED", "ACTIVATION_ENDED" -> {
                String participant = participant(payload, names);
                boolean start = type.equals("ACTIVATION_STARTED");
                Long points = number(payload, start ? "actionPoints" : "unusedActionPoints");
                yield participant == null || points == null ? null
                        : start ? it ? "Turno di " + participant + ": " + points(true, points) + "."
                                : participant + " acts with " + points(false, points) + "."
                        : it ? "Fine del turno di " + participant + ": " + (points == 1 ? "scade " : "scadono ")
                                + points(true, points) + "."
                                : participant + " ends the turn; " + points(false, points)
                                + (points == 1 ? " expires." : " expire.");
            }
            case "PARTICIPANT_MOVED" -> {
                String participant = participant(payload, names);
                String from = token(payload, "from");
                String to = token(payload, "to");
                Long points = number(payload, "actionPoints");
                yield participant == null || from == null || to == null || points == null ? null
                        : it ? "Spostamento di " + participant + ": dalla zona " + from + " alla zona " + to + " ("
                                + points(true, points) + ")."
                        : participant + " moves from zone " + from + " to zone " + to + " for "
                                + points(false, points) + ".";
            }
            case "PARTICIPANT_WITHDREW" -> {
                // P11.5: a careful move toward a way out; which reactions it kept from firing is never stated.
                String participant = participant(payload, names);
                String from = token(payload, "from");
                String to = token(payload, "to");
                Long points = number(payload, "actionPoints");
                yield participant == null || from == null || to == null || points == null ? null
                        : it ? participant + " ripiega con cautela dalla zona " + from + " alla zona " + to + " ("
                                + points(true, points) + ")."
                        : participant + " withdraws carefully from zone " + from + " to zone " + to + " for "
                                + points(false, points) + ".";
            }
            case "COMBAT_SPEECH" -> {
                String speaker = participant(payload, names);
                String recipient = token(payload, "recipientId");
                String words = payload.path("text").isString() ? payload.path("text").asString() : null;
                yield speaker == null || recipient == null || words == null || words.isBlank() ? null
                        : it ? speaker + " dice a " + recipient + ": \"" + words + "\""
                        : speaker + " says to " + recipient + ": \"" + words + "\"";
            }
            case "INTERACTION_ATTEMPTED" -> {
                String participant = participant(payload, names);
                String action = token(payload, "actionId");
                Long points = number(payload, "actionPoints");
                if (participant == null || action == null || points == null) {
                    yield null;
                }
                if ("social".equals(token(payload, "kind"))) {
                    String intent = token(payload, "intent");
                    String target = token(payload, "targetId");
                    yield intent == null || target == null ? null
                            : it ? participant + " tenta " + action + " (" + intent + ") con " + target + " ("
                                    + points(true, points) + ")."
                            : participant + " attempts " + action + " (" + intent + ") with " + target + " for "
                                    + points(false, points) + ".";
                }
                JsonNode passage = payload.path("passage");
                String from = token(passage, "from");
                String to = token(passage, "to");
                if (from == null || to == null || !passage.path("blocked").isBoolean()) {
                    yield null;
                }
                boolean blocked = passage.path("blocked").asBoolean();
                yield it ? participant + " usa " + action + ": il passaggio tra " + from + " e " + to + " ora è "
                        + (blocked ? "chiuso" : "aperto") + " (" + points(true, points) + ")."
                        : participant + " uses " + action + ": the passage between " + from + " and " + to + " is now "
                                + (blocked ? "closed" : "open") + " for " + points(false, points) + ".";
            }
            case "STRIKE_RESOLVED" -> {
                // P11.3: the public outcome of one attack; another participant's defense and Health are never stated.
                String attacker = participant(payload, names);
                String target = token(payload, "targetId");
                String attack = token(payload, "attackId");
                Long total = number(payload, "attackTotal");
                Long damage = number(payload, "damage");
                if (attacker == null || target == null || attack == null || total == null || damage == null
                        || !payload.path("hit").isBoolean()) {
                    yield null;
                }
                if (!payload.path("hit").asBoolean()) {
                    yield it ? attacker + " attacca " + target + " con " + attack + " (totale " + total + ") e manca il bersaglio."
                            : attacker + " attacks " + target + " with " + attack + " (total " + total + ") and misses.";
                }
                boolean strong = payload.path("strongHit").asBoolean();
                yield it ? attacker + " colpisce " + target + " con " + attack + " (totale " + total + ")"
                                + (strong ? ", un colpo forte" : "") + ": " + damage + " danni."
                        : attacker + " hits " + target + " with " + attack + " (total " + total + ")"
                                + (strong ? ", a strong hit" : "") + ": " + damage + " damage.";
            }
            case "OPENING_STRIKE_LAPSED" -> {
                String attacker = participant(payload, names);
                String target = token(payload, "targetId");
                yield attacker == null || target == null ? null
                        : it ? "L'attacco d'apertura di " + attacker + " contro " + target + " non può essere portato."
                        : attacker + "'s opening strike against " + target + " cannot be made.";
            }
            case "GUARD_RAISED" -> {
                String participant = participant(payload, names);
                Long bonus = number(payload, "bonus");
                Long points = number(payload, "actionPoints");
                yield participant == null || bonus == null || points == null ? null
                        : it ? participant + " si mette in guardia: +" + bonus + " alla Guardia ("
                                + points(true, points) + ")."
                        : participant + " takes a guarded stance: +" + bonus + " Guard for " + points(false, points) + ".";
            }
            case "PARTICIPANT_DEFEATED" -> {
                String participant = participant(payload, names);
                yield participant == null ? null
                        : it ? participant + " è fuori combattimento." : participant + " is defeated.";
            }
            case "ENCOUNTER_OUTCOME_PENDING" -> {
                // P11.5: the verdict of the terminal predicates; settlement and its consequences are later events.
                String outcome = token(payload, "outcome");
                String objective = token(payload, "objectiveId");
                // Since P11.5 the round cap can decide a fight; it says so, because no way out was reached.
                boolean capped = payload.path("roundCap").isBoolean() && payload.path("roundCap").asBoolean();
                if (capped) {
                    yield switch (outcome == null ? "" : outcome) {
                        case "STALEMATE" -> it ? "Il limite di round è raggiunto senza un esito: lo scontro finisce in stallo."
                                : "The round limit is reached with no result: the fight ends in a stalemate.";
                        case "ESCAPE" -> it ? "Il limite di round è raggiunto: le parti si separano e il personaggio protagonista si allontana."
                                : "The round limit is reached: the sides break off and the protagonist gets away.";
                        default -> null;
                    };
                }
                yield switch (outcome == null ? "" : outcome) {
                    case "VICTORY" -> it ? "Nessun avversario resta in combattimento: lo scontro è vinto."
                            : "No opponent remains in the fight: it is won.";
                    case "DEFEAT" -> it ? "Il personaggio protagonista è fuori combattimento: lo scontro è perso."
                            : "The protagonist is down: the fight is lost.";
                    case "ESCAPE" -> it ? "La via di fuga è raggiunta: lo scontro resta alle spalle."
                            : "The way out is reached: the fight is left behind.";
                    case "OBJECTIVE" -> objective == null ? null
                            : it ? "L'obiettivo " + objective + " è raggiunto: lo scontro termina."
                            : "Objective " + objective + " is met: the fight ends.";
                    case "AGREEMENT" -> {
                        String terms = token(payload, "termsId");
                        yield terms == null ? null
                                : it ? "I termini " + terms + " sono concordati: lo scontro termina."
                                : "The terms " + terms + " are agreed: the fight ends.";
                    }
                    case "PLAYER_SURRENDER" -> it ? "Il personaggio protagonista si arrende: lo scontro è finito."
                            : "The protagonist surrenders: the fight is over.";
                    case "HOSTILE_SURRENDER" -> it ? "Resa degli avversari: lo scontro è vinto."
                            : "The opposition has surrendered: the fight is won.";
                    default -> null;
                };
            }
            case "ENCOUNTER_SETTLED" -> {
                // P11.5 (ADR 0036): the return to narrative. It names the outcome already stated and says only what settlement
                // itself did: the seconds of an unfinished round and the end of combat effects. Settlement itself awards and
                // moves nothing; the experience its challenge pays has its own event (P13.6-C).
                String outcome = token(payload, "outcome");
                Long seconds = number(payload, "seconds");
                if (outcome == null || seconds == null || !payload.path("effectsEnded").isArray()) {
                    yield null;
                }
                String round = seconds == 0 ? "" : it ? " Il round interrotto conta per intero: " + span(true, seconds) + "."
                        : " The unfinished round counts in full: " + span(false, seconds) + ".";
                String effects = payload.path("effectsEnded").isEmpty() ? ""
                        : it ? " Gli effetti di combattimento ancora attivi terminano." : " The combat effects still active end.";
                yield it ? "Lo scontro è concluso (esito " + outcome + ") e la storia riprende." + round + effects
                        : "The fight is settled (outcome " + outcome + ") and the story resumes." + round + effects;
            }
            case "SOCIAL_CHECK_RESOLVED" -> {
                // P11.5: the public result of a declared check; its difficulty stays internal, as a hidden defense does.
                String participant = participant(payload, names);
                String action = token(payload, "actionId");
                String target = token(payload, "targetId");
                Long total = number(payload, "total");
                if (participant == null || action == null || target == null || total == null
                        || !payload.path("success").isBoolean()) {
                    yield null;
                }
                boolean success = payload.path("success").asBoolean();
                yield it ? "La prova di " + participant + " per " + action + " con " + target + " totalizza " + total
                                + (success ? " e riesce." : " e fallisce.")
                        : participant + "'s check for " + action + " with " + target + " totals " + total
                                + (success ? " and succeeds." : " and fails.");
            }
            case "NEGOTIATION_RESPONDED" -> {
                // P11.5: every statement says that nothing is agreed, so no narration can read a response as an agreement.
                String recipient = participant(payload, names);
                String action = token(payload, "actionId");
                if (recipient == null || action == null) {
                    yield null;
                }
                String response = token(payload, "response");
                if ("REFUSED".equals(response)) {
                    yield it ? recipient + " rifiuta " + action + ": lo scontro continua."
                            : recipient + " refuses " + action + ": the fight goes on.";
                }
                String terms = token(payload, "termsId");
                Long points = number(payload, "cost");
                if (terms == null || points == null || !("OFFERED".equals(response) || "COUNTEROFFERED".equals(response))) {
                    yield null;
                }
                String price = points == 0 ? "" : it ? " (" + points(true, points) + " per accettare)"
                        : " (" + points(false, points) + " to accept)";
                yield "OFFERED".equals(response)
                        ? it ? recipient + " è disponibile ai termini " + terms + price + ": nulla è ancora concordato."
                                : recipient + " is open to the terms " + terms + price + ": nothing is agreed yet."
                        : it ? recipient + " controbatte a " + action + " con i termini " + terms + price + ": nulla è ancora concordato."
                                : recipient + " answers " + action + " with the terms " + terms + price + ": nothing is agreed yet.";
            }
            case "OFFER_ANSWERED" -> {
                String participant = participant(payload, names);
                String terms = token(payload, "termsId");
                String decision = token(payload, "decision");
                if (participant == null || terms == null) {
                    yield null;
                }
                yield "ACCEPTED".equals(decision)
                        ? it ? participant + " accetta i termini " + terms + "." : participant + " accepts the terms " + terms + "."
                        : "DECLINED".equals(decision)
                        ? it ? participant + " respinge i termini " + terms + "." : participant + " declines the terms " + terms + "."
                        : null;
            }
            case "OFFER_LAPSED" -> {
                String recipient = participant(payload, names);
                String terms = token(payload, "termsId");
                yield recipient == null || terms == null ? null
                        : it ? "I termini " + terms + " proposti da " + recipient + " decadono senza risposta."
                        : "The terms " + terms + " from " + recipient + " lapse unanswered.";
            }
            case "PARTICIPANT_SURRENDERED" -> {
                String participant = participant(payload, names);
                yield participant == null ? null : it ? participant + " si arrende." : participant + " surrenders.";
            }
            case "COMBAT_ITEM_USED" -> {
                String participant = participant(payload, names);
                String item = token(payload, "definitionId");
                Long points = number(payload, "actionPoints");
                if (participant == null || item == null || points == null) {
                    yield null;
                }
                String target = payload.has("targetId") ? token(payload, "targetId") : "";
                Long healed = payload.has("healed") ? number(payload, "healed") : Long.valueOf(0);
                if (target == null || healed == null) {
                    yield null;
                }
                String on = target.isEmpty() ? "" : (it ? " su " : " on ") + target;
                String restored = healed <= 0 ? "" : it ? ": recupera " + healed + " Salute" : ": " + healed + " Health restored";
                yield it ? participant + " usa " + item + on + " (" + points(true, points) + ")" + restored + "."
                        : participant + " uses " + item + on + " for " + points(false, points) + restored + ".";
            }
            case "ITEM_READIED" -> {
                // P11.5: one equipment change in a fight; the player's own Guard and armor stay in the receipt.
                String participant = participant(payload, names);
                String item = token(payload, "definitionId");
                String slot = token(payload, "slot");
                String change = token(payload, "change");
                Long points = number(payload, "actionPoints");
                if (participant == null || item == null || slot == null || points == null
                        || !("EQUIPPED".equals(change) || "UNEQUIPPED".equals(change))) {
                    yield null;
                }
                boolean on = "EQUIPPED".equals(change);
                yield it ? participant + (on ? " prepara " : " ripone ") + item + " (" + slot + ", " + points(true, points) + ")."
                        : participant + (on ? " readies " : " stows ") + item + " (" + slot + ") for " + points(false, points) + ".";
            }
            case "ASSESSMENT_RESOLVED" -> {
                // P11.5: the values appear only after a success, and only those the event carries; the difficulty stays internal.
                String participant = participant(payload, names);
                String target = token(payload, "targetId");
                Long total = number(payload, "total");
                if (participant == null || target == null || total == null || !payload.path("success").isBoolean()) {
                    yield null;
                }
                if (!payload.path("success").asBoolean()) {
                    yield it ? participant + " valuta " + target + " (totale " + total + ") senza scoprire nulla."
                            : participant + " assesses " + target + " (total " + total + ") and learns nothing.";
                }
                JsonNode revealed = payload.path("revealed");
                Long health = number(revealed, "health");
                Long maximum = number(revealed, "healthMax");
                Long guard = number(revealed, "guard");
                Long resistance = number(revealed, "resistance");
                Long armor = number(revealed, "armor");
                yield health == null || maximum == null || guard == null || resistance == null || armor == null ? null
                        : it ? participant + " valuta " + target + " (totale " + total + "): Salute " + health + " su " + maximum
                                + ", Guardia " + guard + ", Resistenza " + resistance + ", armatura " + armor + "."
                        : participant + " assesses " + target + " (total " + total + "): Health " + health + " of " + maximum
                                + ", Guard " + guard + ", Resistance " + resistance + ", armor " + armor + ".";
            }
            case "REACTION_RESOLVED" -> {
                // P11.4: which predeclared reaction fired; its Focus, budget and effect on a hidden defense stay unstated.
                String participant = participant(payload, names);
                String reaction = token(payload, "reactionId");
                yield participant == null || reaction == null ? null
                        : it ? participant + " reagisce con " + reaction + "." : participant + " reacts with " + reaction + ".";
            }
            case "REACTION_POLICY_SET" -> {
                String participant = participant(payload, names);
                String reaction = token(payload, "reactionId");
                String mode = token(payload.path("policy"), "mode");
                yield participant == null || reaction == null || mode == null ? null
                        : it ? participant + " imposta la reazione " + reaction + " su " + mode + "."
                        : participant + " sets the reaction " + reaction + " to " + mode + ".";
            }
            case "COMBAT_ABILITY_USED" -> {
                String participant = participant(payload, names);
                String ability = token(payload, "abilityId");
                Long points = number(payload, "actionPoints");
                // A draft's reserved ID is no name (P15.4-B); its wording, which is the player's, stays out of the statement.
                boolean drafted = org.rpgengine.creative.DraftPreview.CANDIDATE_ID.equals(ability);
                // So is a learned recipe's ID, which the player chose.
                boolean recipe = ability != null && ability.startsWith(RECIPE_PREFIX);
                yield participant == null || ability == null || points == null ? null
                        : drafted ? (it ? participant + " usa un'abilità ideata sul momento (" + points(true, points) + ")."
                                : participant + " uses a drafted ability for " + points(false, points) + ".")
                        : recipe ? (it ? participant + " usa una ricetta appresa (" + points(true, points) + ")."
                                : participant + " uses a learned recipe for " + points(false, points) + ".")
                        : it ? participant + " usa " + ability + " (" + points(true, points) + ")."
                        : participant + " uses " + ability + " for " + points(false, points) + ".";
            }
            case "STRIKE_LAPSED" -> {
                String attacker = participant(payload, names);
                String target = token(payload, "targetId");
                yield attacker == null || target == null ? null
                        : it ? "L'attacco di " + attacker + " contro " + target + " non ha effetto."
                        : attacker + "'s attack on " + target + " comes to nothing.";
            }
            case "EFFECTS_RESOLVED" -> effects(payload.path("lines"), it);
            case "QUEST_OBJECTIVE_SATISFIED" -> {
                String quest = token(payload, "questId");
                String objective = token(payload, "objectiveId");
                yield quest == null || objective == null ? null
                        : it ? "Missione " + quest + ": obiettivo raggiunto (" + objective + ")."
                        : "Quest " + quest + ": objective reached (" + objective + ").";
            }
            case "QUEST_COMPLETED", "QUEST_FAILED" -> {
                String quest = token(payload, "questId");
                String outcome = token(payload, "outcomeId");
                boolean done = type.equals("QUEST_COMPLETED");
                yield quest == null || outcome == null ? null
                        : it ? "Missione " + quest + (done ? " completata" : " fallita") + " (esito " + outcome + ")."
                        : "Quest " + quest + (done ? " is completed" : " has failed") + " (outcome " + outcome + ").";
            }
            default -> null;
        };
        return text == null || text.length() > PublicFact.MAX_TEXT ? Optional.empty() : Optional.of(text);
    }

    /**
     * State one step in a contest with a person (P22.12-B): what was tried, whether it helped or offended, and either how the contest
     * ended or that nothing is decided. Neither the dice nor the figures are told.
     */
    private static String contest(boolean it, JsonNode payload, Map<UUID, String> names) {
        String actor = name(payload, "actorId", names);
        String person = name(payload, "counterpartyActorId", names);
        String stake = token(payload, "name");
        String words = token(payload, "statement");
        Long gained = number(payload, "gained");
        String offence = payload.has("offence") ? token(payload, "offence") : "";
        String result = payload.has("result") ? token(payload, "result") : "";
        String outcome = payload.has("outcome") ? token(payload, "outcome") : "";
        if (actor == null || person == null || stake == null || words == null || gained == null || gained < 0 || offence == null
                || result == null || outcome == null || !Set.of("", "won", "lost").contains(result)
                || result.isEmpty() != outcome.isEmpty()) {
            return null;
        }
        String help = gained == 0 ? it ? " Non serve." : " It does not help." : gained == 1 ? it ? " Aiuta." : " It helps."
                : it ? " Aiuta molto." : " It helps a lot.";
        String end = switch (result) {
            case "won" -> (it ? " Alla fine il confronto è vinto: \"" : " In the end it is won: \"") + outcome + "\"";
            case "lost" -> (it ? " Alla fine il confronto è perso: \"" : " In the end it is lost: \"") + outcome + "\"";
            default -> it ? " Nulla è ancora deciso." : " Nothing is decided yet.";
        };
        return (it ? actor + " parla con " + person + ", in gioco c'è \"" : actor + " talks with " + person + "; at stake is \"")
                + stake + "\": \"" + words + "\"." + help
                + (offence.isEmpty() ? "" : (it ? " Offende: \"" : " It offends: \"") + offence + "\".") + end;
    }

    /**
     * State a resolved resource effect. The resolver marks this event public only when every
     * affected actor is the player, so each outcome here is the player's own value.
     */
    private static String effect(boolean it, JsonNode payload, Map<UUID, String> names) {
        String resource = token(payload, "resourceKey");
        if (resource == null || !payload.path("outcomes").isArray() || payload.path("outcomes").isEmpty()) {
            return null;
        }
        var parts = new ArrayList<String>();
        for (JsonNode outcome : payload.path("outcomes")) {
            String actor = name(outcome, "actorId", names);
            String kind = token(outcome, "outcome");
            if (actor == null || kind == null) {
                return null;
            }
            if (kind.equals("NO_RESOURCE")) {
                parts.add(it ? "nessun effetto su " + resource + " per " + actor : actor + " is unaffected (" + resource + ")");
                continue;
            }
            Long before = number(outcome, "before");
            Long after = number(outcome, "after");
            if (kind.equals("NOT_REVIVED") && before != null) {
                // P11.3: ordinary healing leaves a defeated actor where it is.
                parts.add(it ? actor + " resta fuori combattimento (" + resource + " " + before + ")"
                        : actor + " stays defeated (" + resource + " " + before + ")");
                continue;
            }
            if (!(kind.equals("APPLIED") || kind.equals("CLAMPED")) || before == null || after == null) {
                return null;
            }
            parts.add(it ? resource + " di " + actor + ": da " + before + " a " + after
                    : actor + "'s " + resource + " goes from " + before + " to " + after);
        }
        String joined = String.join("; ", parts);
        return (it ? "Effetto: " : "Effect: ") + joined + ".";
    }

    /**
     * Whole-unit duration wording: minutes when the span is a whole number of minutes, otherwise seconds.
     * Every number printed here is one the narration may state.
     */
    private static String span(boolean it, long seconds) {
        if (seconds % 60 == 0) {
            long minutes = seconds / 60;
            return it ? minutes + (minutes == 1 ? " minuto" : " minuti") : minutes + (minutes == 1 ? " minute" : " minutes");
        }
        return it ? seconds + (seconds == 1 ? " secondo" : " secondi") : seconds + (seconds == 1 ? " second" : " seconds");
    }

    /**
     * Say when something happened, to the minute.
     *
     * @param locale language
     * @param seconds world time
     * @return for example {@code 08:30 on day 2}, or null outside the clock
     */
    public static String when(SupportedLocale locale, long seconds) {
        return moment(locale == SupportedLocale.IT, seconds);
    }

    /** A moment of the world clock to the minute, or null when it is missing or outside the clock. */
    private static String moment(boolean it, Long seconds) {
        if (seconds == null || seconds < 0 || seconds > WorldClock.END_SECONDS) {
            return null;
        }
        var at = WorldClock.read(seconds);
        String time = String.format(Locale.ROOT, "%02d:%02d", at.hour(), at.minute());
        return it ? "il giorno " + at.day() + " alle " + time : time + " on day " + at.day();
    }

    /** How a promise ended (P22.5-C), or null when the event does not say it in a known way. It never says more than was seen. */
    private static String promiseEnd(boolean it, String type, JsonNode payload, String debtor, String creditor) {
        if (type.equals("PROMISE_RELEASED")) {
            if ("absent".equals(token(payload, "cause"))) {
                return it ? creditor + " non viene all'incontro con " + debtor + ", e la promessa finisce senza colpa"
                        : creditor + " does not come to the meeting with " + debtor + ", and the promise ends without blame";
            }
            if ("together".equals(token(payload, "cause"))) {
                return it ? creditor + " è già in viaggio con " + debtor + ", e la promessa finisce senza colpa"
                        : creditor + " already travels with " + debtor + ", and the promise ends without blame";
            }
            if ("gone".equals(token(payload, "cause"))) {
                return it ? "Nessuno chiede più a " + debtor + " ciò che doveva a " + creditor + ", e il debito finisce senza colpa"
                        : "Nobody asks " + debtor + " any more for what was owed to " + creditor + ", and the debt ends without blame";
            }
            return it ? creditor + " scioglie " + debtor + " da questa promessa" : creditor + " lets " + debtor + " off this promise";
        }
        String how = token(payload, type.equals("PROMISE_KEPT") ? "basis" : "cause");
        return how == null ? null : switch (type + ":" + how) {
            case "PROMISE_KEPT:word" -> it ? debtor + " dice a " + creditor + " che questa promessa è mantenuta"
                    : debtor + " tells " + creditor + " that this promise is kept";
            case "PROMISE_KEPT:return" -> it ? "Con il ritorno da " + creditor + ", " + debtor + " mantiene questa promessa"
                    : debtor + " has come back to " + creditor + " and keeps this promise";
            case "PROMISE_KEPT:quest" -> it ? debtor + " mantiene questa promessa a " + creditor + ", perché la missione è completata"
                    : debtor + " keeps this promise to " + creditor + ", because the quest is completed";
            case "PROMISE_KEPT:meeting" -> it ? debtor + " e " + creditor + " si incontrano come stabilito"
                    : debtor + " and " + creditor + " meet as agreed";
            case "PROMISE_KEPT:debt" -> it ? debtor + " dà a " + creditor + " quanto doveva"
                    : debtor + " gives " + creditor + " what was owed";
            case "PROMISE_BROKEN:missed" -> it ? "Il tempo è scaduto e " + debtor + " manca all'incontro con " + creditor
                    : "The time is over and " + debtor + " has not come to the meeting with " + creditor;
            case "PROMISE_BROKEN:late" -> it ? "Il tempo è scaduto e " + debtor + " non mantiene questa promessa a " + creditor
                    : "The time is over and " + debtor + " breaks this promise to " + creditor;
            case "PROMISE_BROKEN:failed" -> it ? "La missione è fallita e " + debtor + " non può mantenere questa promessa a " + creditor
                    : "The quest has failed and " + debtor + " cannot keep this promise to " + creditor;
            default -> null;
        };
    }

    /**
     * What a person answers to a question about a romance (P22.7-D), or null when the event does not say it in a known way. An answer other
     * than yes says that nothing else changes, because neither a question nor a no costs anything between the two.
     */
    private static String romance(boolean it, JsonNode payload, String actor, String person) {
        String step = token(payload, "step");
        String answer = token(payload, "answer");
        if (step == null || answer == null) {
            return null;
        }
        if (answer.equals("yes")) {
            return switch (step) {
                case "interested" -> it ? person + " e " + actor + " si dicono di piacersi."
                        : person + " and " + actor + " tell each other that they like each other.";
                case "courting" -> it ? person + " accetta di frequentare " + actor + ": da ora si frequentano."
                        : person + " agrees to see " + actor + " as more than a friend: from now on they are courting.";
                case "together" -> it ? person + " dice di sì a " + actor + ": da ora stanno insieme."
                        : person + " says yes to " + actor + ": from now on they are together.";
                case "committed" -> it ? person + " dice di sì a " + actor + ": si promettono una vita insieme."
                        : person + " says yes to " + actor + ": they promise each other a life together.";
                default -> null;
            };
        }
        String question = switch (step) {
            case "interested" -> it ? "se tra loro potrebbe esserci più di un'amicizia" : "whether there could be more than friendship "
                    + "between them";
            case "courting" -> it ? "di iniziare a frequentarsi" : "whether they could start seeing each other";
            case "together" -> it ? "di stare insieme" : "whether they could be together";
            case "committed" -> it ? "di promettersi una vita insieme" : "whether they could promise each other a life together";
            default -> null;
        };
        String said = answer.equals("no") ? it ? "di no, e non cambierà idea" : "no, and will not think otherwise"
                : answer.equals("not-yet") ? notYet(it, token(payload, "reason"), actor) : null;
        return question == null || said == null ? null
                : it ? actor + " chiede a " + person + " " + question + ". " + person + " risponde " + said
                        + ". Tra loro non cambia nient'altro."
                : actor + " asks " + person + " " + question + ". " + person + " answers " + said
                        + ". Nothing else changes between them.";
    }

    /** Why the answer is "not yet", which is what the player can do something about. */
    private static String notYet(boolean it, String reason, String actor) {
        String why = reason == null ? null : switch (reason) {
            case "exclusive" -> it ? "perché nella vita di " + actor + " c'è già un'altra persona"
                    : "because there is already somebody else in the life of " + actor;
            case "strained" -> it ? "perché prima c'è qualcosa da sistemare tra loro"
                    : "because something between them has to be made good first";
            case "story" -> it ? "perché c'è ancora qualcosa che non hanno vissuto insieme"
                    : "because there is still something they have not been through together";
            case "bond" -> it ? "perché non si conoscono ancora abbastanza" : "because they do not know each other well enough yet";
            case "time" -> it ? "perché è troppo presto" : "because it is too soon";
            default -> null;
        };
        return why == null ? null : (it ? "non ancora, " : "not yet, ") + why;
    }

    /** @return the known display name of the actor referenced by {@code field}, or null */
    private static String name(JsonNode node, String field, Map<UUID, String> names) {
        return known(node.path(field), names);
    }

    /** @return the display names of every referenced actor, or null when any is unknown */
    private static List<String> names(JsonNode array, Map<UUID, String> names) {
        if (!array.isArray()) {
            return null;
        }
        var resolved = new ArrayList<String>();
        for (JsonNode entry : array) {
            String name = known(entry, names);
            if (name == null) {
                return null;
            }
            resolved.add(name);
        }
        return resolved;
    }

    /**
     * Name of an encounter participant (P11.2): the display name of the campaign actor behind it when the payload
     * names one, otherwise its participant ID, as template participants have no campaign actor.
     *
     * @return the name, or null when the payload names an unknown actor or no participant
     */
    /**
     * State the lines of one {@code EFFECTS_RESOLVED} event in order (P11.4). Lines carry only public values: another
     * participant's Health, defense and absorption stay in the internal record. An unknown kind or a missing field gives
     * null, like every other statement, so the caller falls back to the receipt.
     */
    private static String effects(JsonNode lines, boolean it) {
        if (!lines.isArray() || lines.isEmpty()) {
            return null;
        }
        var parts = new ArrayList<String>();
        for (JsonNode line : lines) {
            String holder = token(line, "holderId");
            String effect = token(line, "effectId");
            String kind = token(line, "kind");
            if (kind == null) {
                return null;
            }
            String part = switch (kind) {
                case "APPLIED" -> holder == null || effect == null || token(line, "outcome") == null ? null
                        : it ? holder + " subisce " + effect + " (" + token(line, "outcome") + ")."
                        : holder + " receives " + effect + " (" + token(line, "outcome") + ").";
                case "ENDED" -> holder == null || effect == null ? null
                        : it ? effect + " termina su " + holder + "." : effect + " ends on " + holder + ".";
                case "TICK" -> {
                    Long damage = number(line, "damage");
                    Long healed = number(line, "healed");
                    yield holder == null || effect == null || (damage == null) == (healed == null) ? null
                            : damage != null ? (it ? holder + " perde " + damage + " Salute per " + effect + "."
                                    : holder + " loses " + damage + " Health from " + effect + ".")
                            : (it ? holder + " recupera " + healed + " Salute per " + effect + "."
                                    : holder + " regains " + healed + " Health from " + effect + ".");
                }
                case "DAMAGE" -> {
                    Long damage = number(line, "damage");
                    yield holder == null || damage == null ? null
                            : it ? holder + " perde " + damage + " Salute." : holder + " loses " + damage + " Health.";
                }
                case "HEAL" -> {
                    Long healed = number(line, "healed");
                    yield holder == null || healed == null ? null
                            : it ? holder + " recupera " + healed + " Salute." : holder + " regains " + healed + " Health.";
                }
                case "REACTION_SKIPPED" -> {
                    String reaction = token(line, "reactionId");
                    yield holder == null || reaction == null ? null
                            : it ? "La reazione " + reaction + " di " + holder + " non si attiva."
                            : holder + "'s reaction " + reaction + " does not fire.";
                }
                case "BOUNDED" -> it ? "Altri effetti automatici restano senza esito in questo passaggio."
                        : "Further automatic effects are skipped in this step.";
                default -> null;
            };
            if (part == null) {
                return null;
            }
            parts.add(part);
        }
        return String.join(" ", parts);
    }

    private static String participant(JsonNode payload, Map<UUID, String> names) {
        if (payload.has("actorId")) {
            return name(payload, "actorId", names);
        }
        return token(payload, "participantId");
    }

    /** @return a count of action points with the singular or plural noun of the locale (P11.2) */
    private static String points(boolean it, long count) {
        return count + (it ? count == 1 ? " punto azione" : " punti azione" : count == 1 ? " action point" : " action points");
    }

    /** @return the display name of the actor whose UUID text is {@code reference}, or null */
    private static String known(JsonNode reference, Map<UUID, String> names) {
        if (!reference.isString()) {
            return null;
        }
        try {
            return names.get(UUID.fromString(reference.asString()));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    /** @return every actor identity a supported payload may reference, for one bounded name lookup */
    public static List<UUID> referencedActors(JsonNode payload) {
        var actors = new ArrayList<UUID>();
        for (String field : List.of("actorId", "speakerActorId", "recipientActorId", "fromActorId", "toActorId",
                "counterpartyActorId", "informantActorId", "debtorActorId", "creditorActorId", "subjectActorId", "byActorId")) {
            add(payload.path(field), actors);
        }
        payload.path("targetActorIds").forEach(entry -> add(entry, actors));
        payload.path("withActorIds").forEach(entry -> add(entry, actors));
        payload.path("outcomes").forEach(outcome -> add(outcome.path("actorId"), actors));
        return actors;
    }

    /** How a life changes, or null for a change this version does not know. */
    private static String lifeChange(boolean it, String before, String after, String person) {
        return before == null || after == null ? null : switch (after) {
            case "dead" -> it ? person + " muore." : person + " dies.";
            case "away" -> it ? person + " se ne va da questi luoghi." : person + " leaves these parts.";
            case "captive" -> it ? person + " perde la libertà." : person + " is taken captive.";
            case "active" -> before.equals("captive") ? it ? person + " torna in libertà." : person + " is free again."
                    : it ? person + " è di ritorno." : person + " is back.";
            default -> null;
        };
    }

    /** Collect one well-formed UUID reference; anything else is ignored and later reads as unknown. */
    private static void add(JsonNode reference, List<UUID> actors) {
        if (reference.isString()) {
            try {
                actors.add(UUID.fromString(reference.asString()));
            } catch (IllegalArgumentException malformed) {
                // An unknown reference makes the statement empty, which falls back to the receipt.
            }
        }
    }

    /** @return the comma-joined {@code quantity × definition} lines of a trade side, or null when malformed */
    private static String lines(JsonNode array) {
        if (!array.isArray() || array.isEmpty()) {
            return null;
        }
        var parts = new ArrayList<String>();
        for (JsonNode line : array) {
            String item = token(line, "definitionId");
            Long quantity = number(line, "quantity");
            if (item == null || quantity == null) {
                return null;
            }
            parts.add(quantity + " × " + item);
        }
        return String.join(", ", parts);
    }

    /** @return a non-blank string field, or null */
    private static String token(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() && !value.asString().isBlank() ? value.asString() : null;
    }

    /** @return an exact integral field, or null */
    private static Long number(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isIntegralNumber() && value.canConvertToLong() ? value.longValue() : null;
    }
}
