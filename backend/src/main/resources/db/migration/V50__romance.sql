-- P22.7-D: the optional romance module (docs/10 section 6, docs/37 section 9, docs/adr/0091).
--
-- What the player allows in one campaign. Without a row there is no romance. It belongs to the player and not to the world: it changes
-- no revision and writes no event, but the rule gate reads it at admission and again at commit.

create table campaign_romance (
    campaign_id     uuid    primary key references campaign (id) on delete restrict,
    enabled         boolean not null,
    -- The player's word that the protagonist is an adult.
    adult_confirmed boolean not null,
    -- The last step the player wants to be offered.
    farthest        text    not null check (farthest in ('INTERESTED', 'COURTING', 'TOGETHER', 'COMMITTED')),
    -- Told with words and small gestures only. No setting makes it more explicit.
    reserved        boolean not null,
    constraint campaign_romance_adult_ck check (adult_confirmed or not enabled)
);

-- A step that was agreed to, a question that got another answer, and an ending are remembered by the person.
alter table actor_episode
    drop constraint actor_episode_kind_check,
    add constraint actor_episode_kind_check check (kind in ('TALK', 'LESSON', 'GIFT', 'DECLINED', 'TRADE', 'DEED', 'PROMISE_MADE',
        'PROMISE_KEPT', 'PROMISE_BROKEN', 'PROMISE_RELEASED', 'DEEPENED', 'COURTED', 'ROMANCE', 'PARTED', 'TAKEN', 'FREED', 'WENT_AWAY',
        'CAME_BACK', 'DIED', 'FIGHT', 'JOINED', 'LEFT'));
