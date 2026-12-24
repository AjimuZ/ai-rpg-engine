-- P13.6-B: the player's advancement record (docs/12 section 9, docs/adr/0063).
--
-- Cumulative experience, the level it reached and the points not yet spent live beside the attributes and ranks they
-- change, so one compare-and-set on character_state.row_version covers an award or a purchase. Existing characters
-- start at level 1 with nothing pending, which is what they had without this record.

alter table character_state
    add column experience bigint not null default 0,
    add column level integer not null default 1,
    add column training_points integer not null default 0,
    add column attribute_points integer not null default 0;

-- A level needs its threshold, 50 * L * (L - 1); a pack's maximum level may keep it lower than the experience allows.
-- Each gained level grants one training point and each even one an attribute point, so more can never be pending.
alter table character_state
    add constraint character_state_experience_ck check (experience between 0 and 1000000000),
    add constraint character_state_level_ck check (level >= 1 and experience >= 50::bigint * level * (level - 1)),
    add constraint character_state_training_ck check (training_points between 0 and level - 1),
    add constraint character_state_attribute_ck check (attribute_points between 0 and level / 2);

-- Experience and levels are never taken back; only points are spent.
create trigger character_state_progress before update on character_state
    for each row execute function reject_counter_decrease('character_state_progress', 'experience', 'level');
