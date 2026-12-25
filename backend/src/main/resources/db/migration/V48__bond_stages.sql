-- P22.7-B: a bond grows by scenes and is never taken back (docs/10 section 6, docs/37 section 9, docs/adr/0084).
--
-- The public event BOND_DEEPENED is the only record of a stage that has begun. Two people begin each stage once.

create unique index campaign_event_bond_stage_uk on campaign_event
    (campaign_id, (payload ->> 'counterpartyActorId'), (payload ->> 'actorId'), (payload ->> 'stageId'))
    where event_type = 'BOND_DEEPENED';

-- What people remember of it, and of a gift they did not take.
alter table actor_episode
    drop constraint actor_episode_kind_check,
    add constraint actor_episode_kind_check check (kind in ('TALK', 'LESSON', 'GIFT', 'DECLINED', 'TRADE', 'DEED', 'PROMISE_MADE',
        'PROMISE_KEPT', 'PROMISE_BROKEN', 'PROMISE_RELEASED', 'DEEPENED', 'TAKEN', 'FREED', 'WENT_AWAY', 'CAME_BACK', 'DIED', 'FIGHT',
        'JOINED', 'LEFT'));
