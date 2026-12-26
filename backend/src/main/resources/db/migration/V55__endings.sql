-- P22.11-C: named endings (docs/09 section 7, docs/adr/0098).
--
-- The public event ENDING_REACHED is the only record of an ending. A route of the story ends once in a campaign, whichever of its endings
-- comes first.

create unique index campaign_event_ending_route_uk on campaign_event (campaign_id, (payload ->> 'route'))
    where event_type = 'ENDING_REACHED';

-- The in-game book gets a section for them.
alter table book_page_mark
    drop constraint book_page_mark_section_check,
    add constraint book_page_mark_section_check check (section in ('places', 'people', 'things', 'recipes', 'quests', 'tales', 'factions',
        'adversaries', 'endings', 'chronicle'));
