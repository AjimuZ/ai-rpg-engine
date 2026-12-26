package org.rpgengine.campaign;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.rpgengine.content.CampaignCalendar;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.content.Definition;
import org.rpgengine.content.MerchantTerms;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.world.LifeStatus;
import org.rpgengine.world.NpcSchedule;

/**
 * Decides which NPCs exist when a campaign starts, and where: one for every {@code npc} definition of the campaign's pinned
 * packs, where its schedule puts it when the campaign begins, or at the definition's own {@code location} without a schedule. The
 * compiler already requires that location to be the one a schedule gives at 00:00, when a campaign without a calendar begins; a
 * calendar can set another hour (P22.10). An NPC with a {@code merchant} block also gets its goods and its money
 * (P17.1-D.2); nobody else owns anything.
 *
 * <p>Pure: it reads the compiled packs and writes nothing, so a refusal leaves no partial campaign. Secret NPCs are placed
 * like the others. Placement discloses nothing: the perception rules decide who the player may see, and they also hide an NPC
 * whose definition is secret until it is revealed.
 */
final class NpcPlacement {
    /** Most NPCs one campaign starts with; the compiler warns the author of a pack that declares more. */
    static final int MAX_NPCS = PackCompiler.CAMPAIGN_NPCS_MAX;
    /** Longest actor name the schema stores. */
    static final int MAX_NAME = PackCompiler.NPC_NAME_MAX;
    /** Longest canonical ID an actor stores; an ID qualified by the longest legal pack ID can exceed it by one character. */
    private static final int MAX_ID = 256;
    /** What a name shows as one space. A control character is legal in pack text, but later contracts and storage refuse it. */
    private static final Pattern GAP = Pattern.compile("[\\p{Cc}\\s]+");

    /** Static resolution only. */
    private NpcPlacement() { }

    /**
     * One NPC of a new campaign.
     *
     * @param definitionId canonical definition ID: the local ID for the root pack, {@code pack#id} for a dependency; unique in
     *        one result, so it finds the actor made from it
     * @param name display name in the campaign's language, else in the pack's source language; never blank, at most
     *        {@value #MAX_NAME} characters
     * @param knownAs what the player calls it until the name is learned, in the same language and within the same limit; null
     *        when the name is public
     * @param locationId canonical ID of the location it starts at; null for somebody who starts away or dead
     * @param life status it starts with (P22.6-A)
     * @param goods stacks a merchant starts with, its money included (P17.1-D.2); empty for everybody else
     */
    record Placed(String definitionId, String name, String knownAs, String locationId, LifeStatus life,
            List<MerchantTerms.Goods> goods) {
        /** Freeze the stacks. */
        Placed {
            goods = List.copyOf(goods);
        }

        /** Somebody who trades nothing. */
        Placed(String definitionId, String name, String knownAs, String locationId, LifeStatus life) {
            this(definitionId, name, knownAs, locationId, life, List.of());
        }
    }

    /**
     * Resolve every NPC of the pinned closure.
     *
     * @param snapshot compiled closure of the pinned revision
     * @param locale narrative language of the new campaign, which decides the stored names
     * @return the NPCs ordered by canonical definition ID; empty when no pack declares one
     * @throws CampaignCreationFailure {@code CONTENT_UNSUPPORTED} when the closure declares more than {@link #MAX_NPCS} NPCs,
     *         an ID longer than an actor stores, a merchant whose goods from a dependency cannot be traded, or two calendars
     */
    static List<Placed> resolve(CampaignPackSnapshot snapshot, SupportedLocale locale) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(locale, "locale");
        long start = calendar(snapshot).start();
        var placed = new ArrayList<Placed>();
        for (CompiledPack pack : snapshot.packs().values()) {
            for (Definition definition : pack.definitions()) {
                if (!definition.kind().equals("npc")) {
                    continue;
                }
                String id = snapshot.resolve(pack, definition.id(), "npc").id();
                var life = LifeStatus.start(definition.data());
                // A captive may start where it is held instead of where it lives.
                String place = life == LifeStatus.CAPTIVE && ((Map<?, ?>) definition.data().get("life")).get("at") instanceof String held
                        ? held : (String) definition.data().get("location");
                String location = life.placed() ? snapshot.resolve(pack, place, "location").id() : null;
                // Only somebody who lives their life follows a routine, as during play.
                var routine = life == LifeStatus.ACTIVE ? NpcSchedule.declared(definition.data().get("schedule"),
                        named -> snapshot.resolve(pack, named, "location").id()) : null;
                if (routine != null) {
                    location = routine.locationAt(start);
                }
                if (placed.size() == MAX_NPCS || id.length() > MAX_ID || location != null && location.length() > MAX_ID) {
                    throw new CampaignCreationFailure(CampaignCreationFailure.Kind.CONTENT_UNSUPPORTED);
                }
                placed.add(new Placed(id, name(pack.localization().resolve(definition.id(), "/name", locale.tag()).text(),
                        definition.id()), definition.data().get("knownAs") == null ? null
                        : name(pack.localization().resolve(definition.id(), "/knownAs", locale.tag()).text(), definition.id()),
                        location, life, goods(snapshot, pack, definition)));
            }
        }
        // The closure is an unordered map, so the order is fixed here.
        placed.sort(Comparator.comparing(Placed::definitionId));
        return List.copyOf(placed);
    }

    /**
     * The calendar a new campaign lives by.
     *
     * @param snapshot compiled closure of the pinned revision
     * @return the calendar, which says what the clock shows when the campaign begins
     * @throws CampaignCreationFailure {@code CONTENT_UNSUPPORTED} when more than one pack of the closure declares one
     */
    static WorldCalendar calendar(CampaignPackSnapshot snapshot) {
        try {
            return CampaignCalendar.of(snapshot);
        } catch (IllegalArgumentException several) {
            throw new CampaignCreationFailure(CampaignCreationFailure.Kind.CONTENT_UNSUPPORTED);
        }
    }

    /**
     * What a merchant starts with. The compiler has checked every item of its own pack, so only an item of a dependency can be
     * refused here: one without a value, or with a stack limit the declared quantity does not fit.
     */
    private static List<MerchantTerms.Goods> goods(CampaignPackSnapshot snapshot, CompiledPack pack, Definition npc) {
        try {
            return MerchantTerms.of(snapshot, pack, npc).map(MerchantTerms::goods).orElse(List.of());
        } catch (IllegalArgumentException untradable) {
            throw new CampaignCreationFailure(CampaignCreationFailure.Kind.CONTENT_UNSUPPORTED);
        }
    }

    /**
     * Fit an authored name into what an actor stores: one line without control characters, and not longer than the limit. A
     * pack may declare a longer text (the compiler warns about it), and a name cut with an ellipsis is better than a pack that
     * can start no campaign. A surrogate pair is never split.
     *
     * @param authored name as the pack or its translation gives it
     * @param definition local definition ID, the name of an NPC whose authored name has nothing to show
     */
    static String name(String authored, String definition) {
        String shown = GAP.matcher(authored).replaceAll(" ").strip();
        String name = shown.isEmpty() ? definition : shown;
        if (name.length() <= MAX_NAME) {
            return name;
        }
        int end = MAX_NAME - 1;
        if (Character.isHighSurrogate(name.charAt(end - 1))) {
            end--;
        }
        return name.substring(0, end).stripTrailing() + "…";
    }
}
