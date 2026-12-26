-- P22.11: moments the author wrote, which begin by themselves and may ask for a choice (docs/09 section 7, docs/adr/0097).
--
-- The public events MOMENT_BEGAN and MOMENT_ENDED are the only record. These indexes keep what a retried or a doubled command could break:
-- a command begins at most one moment, each offer of a moment begins once, and a moment is over once.

create unique index campaign_event_moment_command_uk on campaign_event (campaign_id, state_revision)
    where event_type = 'MOMENT_BEGAN';
create unique index campaign_event_moment_offer_uk on campaign_event (campaign_id, (payload ->> 'momentId'), (payload ->> 'offer'))
    where event_type = 'MOMENT_BEGAN';
create unique index campaign_event_moment_over_uk on campaign_event (campaign_id, (payload ->> 'momentId'))
    where event_type = 'MOMENT_ENDED' and payload ->> 'over' = 'true';

-- What the player chose can change a bond, wherever the person is. cause_ref names the moment, so its causes share one limit.
alter table relationship_change
    drop constraint relationship_change_cause_check,
    drop constraint relationship_change_cause_ref_ck,
    add constraint relationship_change_cause_check check (cause in ('SPOKEN_TO', 'GIFT', 'TRADE', 'PROMISE_KEPT', 'PROMISE_BROKEN',
        'QUEST_ENDED', 'ENCOUNTER_ENDED', 'DEED', 'MOMENT_CHOSEN')),
    add constraint relationship_change_cause_ref_ck check ((cause in ('QUEST_ENDED', 'ENCOUNTER_ENDED', 'DEED', 'MOMENT_CHOSEN'))
        = (cause_ref is not null));
