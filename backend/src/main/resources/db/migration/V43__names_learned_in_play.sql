-- P22.4-B: names learned in play (docs/09 section 5, docs/adr/0076).
--
-- A person may be known by a public label, such as "Ferry keeper", until somebody learns their name. Knowing the name is
-- typed knowledge like any other: a current TRUE claim about the person with the property "name", and either the current belief
-- of whoever knows it or common disclosure. Without a label the name is public, which is what every existing person keeps.

alter table actor
    add column known_as text check (known_as is null or char_length(known_as) between 1 and 120);

-- The label is part of who the person is from the start; learning the name never rewrites it.
drop trigger actor_frozen on actor;
create trigger actor_frozen before update on actor
    for each row execute function reject_frozen_change('actor_frozen', 'id', 'campaign_id', 'kind',
        'definition_id', 'known_as', 'created_revision', 'created_at');

-- Whether a viewer knows a person's name. People of the world know each other; a player's character knows its own name, the
-- public ones and those it has learned. An unknown viewer knows only public names.
create function actor_name_known(viewer uuid, person actor) returns boolean
    language sql stable as $$
    select person.known_as is null
        or coalesce(viewer = person.id, false)
        or exists (select 1 from actor v
            where v.campaign_id = person.campaign_id and v.id = viewer and v.kind <> 'CHARACTER')
        or exists (select 1 from knowledge_claim c
            where c.campaign_id = person.campaign_id and c.subject_ref = 'actor:' || person.id::text
              and c.predicate = 'PROPERTY' and c.qualifier = 'name' and c.truth = 'TRUE'
              and c.superseded_revision is null
              and (c.disclosure = 'COMMON' or exists (select 1 from knowledge_belief b
                where b.campaign_id = c.campaign_id and b.claim_id = c.id and b.holder_actor_id = viewer
                  and b.superseded_revision is null and b.stance in ('KNOWS', 'BELIEVES'))))
$$;

-- What a viewer calls a person. Every query that shows or sorts names for a player uses it: sorting by the real name would
-- already tell something about it.
create function actor_name_for(viewer uuid, person actor) returns text
    language sql stable as $$
    select case when actor_name_known(viewer, person) then person.display_name else person.known_as end
$$;
