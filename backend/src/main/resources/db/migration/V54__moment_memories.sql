-- P22.11-B: people remember the authored moments they were part of (docs/05, docs/adr/0097).
--
-- A moment that only tells something, and what the player's character decided in one that asked. One that passes is no memory.

alter table actor_episode
    drop constraint actor_episode_kind_check,
    add constraint actor_episode_kind_check check (kind in ('TALK', 'LESSON', 'GIFT', 'DECLINED', 'TRADE', 'DEED', 'PROMISE_MADE',
        'PROMISE_KEPT', 'PROMISE_BROKEN', 'PROMISE_RELEASED', 'DEEPENED', 'COURTED', 'ROMANCE', 'PARTED', 'TAKEN', 'FREED', 'WENT_AWAY',
        'CAME_BACK', 'DIED', 'FIGHT', 'SCENE', 'CHOICE', 'JOINED', 'LEFT'));
