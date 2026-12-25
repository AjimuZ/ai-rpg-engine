-- P22.7-A: bonds follow what the player does, not how often (docs/10 section 6, docs/37 section 9, docs/adr/0083).
--
-- Besides what is done to a person, the end of a quest or of a fight can change a bond: by name, or by the deed the author sees in it.
-- cause_ref says which quest, fight or deed it was, so that pacing and limits can count one cause apart from another. Rows written
-- before this migration have none of the new causes and stay as they are.

alter table relationship_change
    drop constraint relationship_change_cause_check,
    drop constraint relationship_change_ordinal_check,
    -- Canonical ID of the quest or encounter, or the deed.
    add column cause_ref text check (length(cause_ref) between 1 and 300),
    add constraint relationship_change_cause_check check (cause in ('SPOKEN_TO', 'GIFT', 'TRADE', 'PROMISE_KEPT', 'PROMISE_BROKEN',
        'QUEST_ENDED', 'ENCOUNTER_ENDED', 'DEED')),
    -- Order of the change within its commit (Relationships.MAX_CHANGES).
    add constraint relationship_change_ordinal_check check (ordinal between 0 and 255),
    add constraint relationship_change_cause_ref_ck check ((cause in ('QUEST_ENDED', 'ENCOUNTER_ENDED', 'DEED')) = (cause_ref is not null));
