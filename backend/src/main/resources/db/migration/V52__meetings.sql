-- P22.10-D: a meeting is a promise to be at a place while a span of time lasts (docs/09 section 7, docs/adr/0096).
--
-- The place is the subject of the commitment and the end of the span is its due time, so only the beginning is new. A commitment without
-- it is no meeting. The beginning belongs to what was agreed: like the other terms it never changes afterwards.

alter table actor_commitment
    add column from_world_time bigint,
    add constraint actor_commitment_meeting_ck check (from_world_time is null or (kind = 'PROMISE' and from_world_time >= 0
        and subject_ref is not null and subject_ref like 'location:%'
        and due_world_time is not null and from_world_time < due_world_time));

-- One meeting at a time between the same two people.
create unique index actor_commitment_meeting_uk on actor_commitment (campaign_id, debtor_actor_id, creditor_actor_id)
    where status = 'OPEN' and from_world_time is not null;
-- Who has to be where now is read by every commit.
create index actor_commitment_meeting_idx on actor_commitment (campaign_id, due_world_time) where from_world_time is not null;

drop trigger actor_commitment_frozen on actor_commitment;
create trigger actor_commitment_frozen before update on actor_commitment
    for each row execute function reject_frozen_change('actor_commitment_frozen', 'id', 'campaign_id', 'kind',
        'debtor_actor_id', 'creditor_actor_id', 'subject_ref', 'terms', 'terms_locale', 'quoted', 'disclosure',
        'from_world_time', 'due_world_time', 'made_revision', 'made_world_time', 'made_event_sequence');
