-- P22.12-B: contests with a person, step by step (docs/09 section 7, docs/adr/0100).
--
-- The public events CONTEST_STEP are the only record. Every step changes how far the player has come or how strained the person is, and
-- neither goes back within a round, so a retried or a doubled command cannot count a step twice.

create unique index campaign_event_contest_step_uk on campaign_event (campaign_id, (payload ->> 'contestId'), (payload ->> 'round'),
    (payload ->> 'goal'), (payload ->> 'pressure')) where event_type = 'CONTEST_STEP';

-- The person remembers how it ended.
alter table actor_episode
    drop constraint actor_episode_kind_check,
    add constraint actor_episode_kind_check check (kind in ('TALK', 'LESSON', 'GIFT', 'DECLINED', 'TRADE', 'DEED', 'PROMISE_MADE',
        'PROMISE_KEPT', 'PROMISE_BROKEN', 'PROMISE_RELEASED', 'DEEPENED', 'COURTED', 'ROMANCE', 'PARTED', 'TAKEN', 'FREED', 'WENT_AWAY',
        'CAME_BACK', 'DIED', 'FIGHT', 'SCENE', 'CHOICE', 'CONTEST', 'JOINED', 'LEFT'));

-- How it ended can change the bond. cause_ref is the person's own name for the contest, so its causes share one limit.
alter table relationship_change
    drop constraint relationship_change_cause_check,
    drop constraint relationship_change_cause_ref_ck,
    add constraint relationship_change_cause_check check (cause in ('SPOKEN_TO', 'GIFT', 'TRADE', 'PROMISE_KEPT', 'PROMISE_BROKEN',
        'QUEST_ENDED', 'ENCOUNTER_ENDED', 'DEED', 'MOMENT_CHOSEN', 'CONTEST_ENDED')),
    add constraint relationship_change_cause_ref_ck check ((cause in ('QUEST_ENDED', 'ENCOUNTER_ENDED', 'DEED', 'MOMENT_CHOSEN',
        'CONTEST_ENDED')) = (cause_ref is not null));
