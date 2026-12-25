-- P22.6-B: what each person of the world was part of or saw (docs/08, docs/37 section 6, docs/adr/0081).
--
-- One immutable row for each person and public event: the event says what happened, the row says that this person can remember it.
-- Nothing is copied from the event, so a memory can never say more than the event does. Without a row the person does not remember,
-- and nothing is guessed for what happened before this migration.

create table actor_episode (
    campaign_id        uuid    not null references campaign (id) on delete restrict,
    actor_id           uuid    not null,
    event_sequence     bigint  not null,
    -- TARGET: it happened to or with this person. WITNESS: the person stood by. TOLD: it concerns the person, who was elsewhere.
    role               text    not null check (role in ('TARGET', 'WITNESS', 'TOLD')),
    kind               text    not null check (kind in ('TALK', 'LESSON', 'GIFT', 'TRADE', 'DEED', 'PROMISE_MADE', 'PROMISE_KEPT',
                           'PROMISE_BROKEN', 'PROMISE_RELEASED', 'TAKEN', 'FREED', 'WENT_AWAY', 'CAME_BACK', 'DIED', 'FIGHT',
                           'JOINED', 'LEFT')),
    -- Whether the player's character saw this person there. Somebody hidden remembers too: only their own answer may tell it (P22.6-C).
    noticed            boolean not null,
    -- Never crowded out by later memories.
    pinned             boolean not null,
    -- Canonical place where it happened; unknown for somebody who was elsewhere.
    location_id        text,
    episode_revision   bigint  not null check (episode_revision > 0),
    episode_world_time bigint  not null check (episode_world_time >= 0),
    primary key (campaign_id, actor_id, event_sequence),
    constraint actor_episode_actor_fk foreign key (campaign_id, actor_id)
        references actor (campaign_id, id) on delete restrict,
    constraint actor_episode_event_fk foreign key (campaign_id, event_sequence)
        references campaign_event (campaign_id, sequence) on delete restrict,
    constraint actor_episode_told_ck check (role <> 'TOLD' or location_id is null and not noticed)
);

create trigger actor_episode_immutable before update or delete on actor_episode
    for each row execute function reject_mutation();
create trigger actor_episode_provenance before insert on actor_episode
    for each row execute function require_event_at_revision('event_sequence', 'episode_revision');

-- What a person of the world says reaches the player, so it is remembered only when the player could know it too.
create function guard_actor_episode() returns trigger language plpgsql as $$
begin
    if not exists (select 1 from campaign_event e where e.campaign_id = new.campaign_id and e.sequence = new.event_sequence
            and e.visibility = 'PUBLIC') then
        raise exception using errcode = 'check_violation', constraint = 'actor_episode_public',
            message = 'actor_episode_public: only a public event is remembered';
    end if;
    if not exists (select 1 from actor a where a.campaign_id = new.campaign_id and a.id = new.actor_id and a.kind = 'NPC'
            and a.life_status <> 'DEAD') then
        raise exception using errcode = 'check_violation', constraint = 'actor_episode_person',
            message = 'actor_episode_person: only a living person of the world remembers';
    end if;
    return new;
end;
$$;
create trigger actor_episode_guard before insert on actor_episode
    for each row execute function guard_actor_episode();
