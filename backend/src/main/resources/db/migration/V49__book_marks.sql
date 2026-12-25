-- P22.9-C: what the player keeps beside the in-game book (docs/37 section 8, docs/adr/0090).
--
-- A mark belongs to the player and not to the world: it changes no revision, writes no event and no rule reads it.

create table book_page_mark (
    campaign_id     uuid    not null references campaign (id) on delete restrict,
    section         text    not null check (section in ('places', 'people', 'things', 'recipes', 'quests', 'tales', 'factions',
                                'adversaries', 'chronicle')),
    -- The reference of an entry inside its section, or '' for the section as a whole.
    ref             text    not null check (char_length(ref) <= 600),
    -- World revision up to which the player has read it, or null when only the columns below were set.
    opened_revision bigint  check (opened_revision >= 0),
    pinned          boolean not null default false,
    note            text    check (char_length(note) between 1 and 2000),
    -- Whether the narrator is told the note, as an opinion of the player.
    shared          boolean not null default false,
    -- Raised by every change of the last three, so that an old page cannot overwrite a newer note.
    mark_version    bigint  not null default 0 check (mark_version >= 0),
    primary key (campaign_id, section, ref),
    -- A section, and the chronicle, only know how far they were read.
    constraint book_page_mark_page_ck check (ref <> '' and section <> 'chronicle' or not pinned and note is null),
    constraint book_page_mark_chronicle_ck check (section <> 'chronicle' or ref = ''),
    constraint book_page_mark_shared_ck check (not shared or note is not null and char_length(note) <= 200)
);
