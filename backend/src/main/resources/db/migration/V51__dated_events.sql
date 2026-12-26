-- P22.10-B: a dated event of the adventure's calendar is told once in a campaign (docs/09 section 6, docs/adr/0094).
--
-- The public event DATED_EVENT is the only record that it was told; whether it happened follows from the clock alone.

create unique index campaign_event_dated_uk on campaign_event (campaign_id, (payload ->> 'eventId'))
    where event_type = 'DATED_EVENT';
