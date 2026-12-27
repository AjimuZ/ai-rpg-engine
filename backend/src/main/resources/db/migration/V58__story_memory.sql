-- P22.13-D: whether a playthrough has a story memory (docs/08 section 8, docs/adr/0107).
--
-- The player's decision for one campaign: a model may be asked for summaries, chapters and books of it in the background. Without a row it
-- may not. It belongs to the player and not to the world: it changes no revision and writes no event.

create table campaign_story_memory (
    campaign_id uuid    primary key references campaign (id) on delete restrict,
    enabled     boolean not null
);
