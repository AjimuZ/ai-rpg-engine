-- P22.6-A: whether a person of the world is there, away, held or dead (docs/09 section 5, docs/adr/0080).
--
-- Somebody away or dead is in no place, so nothing that asks who is present finds them: they cannot be seen, spoken to or
-- traded with. Every change is one immutable row with the event that brought it about, and the status follows from it. What the
-- player knows about it is not here: that is a claim and a belief like any other knowledge. Existing people are ACTIVE.

alter table actor
    add column life_status text not null default 'ACTIVE'
        constraint actor_life_ck check (life_status in ('ACTIVE', 'AWAY', 'CAPTIVE', 'DEAD')),
    -- Only people of the world have a life the pack decides about; a character of the player is never taken away by it.
    add constraint actor_life_kind_ck check (kind = 'NPC' or life_status = 'ACTIVE'),
    add constraint actor_life_place_ck check (life_status in ('ACTIVE', 'CAPTIVE') or location_id is null);

create table actor_life_change (
    campaign_id        uuid   not null references campaign (id) on delete restrict,
    actor_id           uuid   not null,
    -- The change as the person's definition names it. It happens at most once in a campaign.
    change_id          text   not null check (change_id ~ '^[a-z][a-z0-9._:-]{0,127}$'),
    status_before      text   not null check (status_before in ('ACTIVE', 'AWAY', 'CAPTIVE')),
    status_after       text   not null check (status_after in ('ACTIVE', 'AWAY', 'CAPTIVE', 'DEAD')),
    -- The pack fact that says what happened (V44), which nobody can tell before.
    fact_ref           text   not null check (fact_ref ~
                           '^[a-z][a-z0-9._:-]{0,127}(#[a-z][a-z0-9._:-]{0,127})?/[a-z][a-z0-9._:-]{0,127}$'),
    changed_revision   bigint not null check (changed_revision > 0),
    changed_world_time bigint not null check (changed_world_time >= 0),
    event_sequence     bigint not null,
    primary key (campaign_id, actor_id, change_id),
    constraint actor_life_change_actor_fk foreign key (campaign_id, actor_id)
        references actor (campaign_id, id) on delete restrict,
    constraint actor_life_change_event_fk foreign key (campaign_id, event_sequence)
        references campaign_event (campaign_id, sequence) on delete restrict,
    constraint actor_life_change_moves_ck check (status_after <> status_before),
    -- One change of one person per commit, so the order of a life is the order of its revisions.
    constraint actor_life_change_revision_uk unique (campaign_id, actor_id, changed_revision)
);
create trigger actor_life_change_immutable before update or delete on actor_life_change
    for each row execute function reject_mutation();
create trigger actor_life_change_provenance before insert on actor_life_change
    for each row execute function require_event_at_revision('event_sequence', 'changed_revision');

-- A status changes only with its recorded cause, and the dead stay dead.
create function guard_actor_life() returns trigger language plpgsql as $$
begin
    if old.life_status = 'DEAD' then
        raise exception using errcode = 'check_violation', constraint = 'actor_life_final',
            message = 'actor_life_final: a dead person does not return';
    end if;
    if not exists (select 1 from actor_life_change l join campaign c on c.id = l.campaign_id
            where l.campaign_id = new.campaign_id and l.actor_id = new.id and l.changed_revision = c.state_revision
              and l.status_before = old.life_status and l.status_after = new.life_status) then
        raise exception using errcode = 'check_violation', constraint = 'actor_life_cause',
            message = 'actor_life_cause: a life status changes only with the change recorded at this revision';
    end if;
    return new;
end;
$$;
create trigger actor_life before update of life_status on actor
    for each row when (old.life_status is distinct from new.life_status) execute function guard_actor_life();
