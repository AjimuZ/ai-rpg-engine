-- P22.5-A: which fact of the pinned pack a claim states (docs/adr/0077).
--
-- A fact with an ID is registered once in a campaign, whoever tells it. The reference is the fact's owner, a canonical place or
-- NPC definition, and its ID there: "ferry-keeper/remembers", "test:dep#mill/wheel". It is content, not an identity of a row, so it
-- stays the same when a campaign is restored as a copy with new identities. Claims about anything else have none, which is
-- what every existing claim keeps. A correction writes a successor without a reference: the fact as the pack wrote it is over.

alter table knowledge_claim
    add column fact_ref text constraint knowledge_claim_fact_ck check (fact_ref is null or (predicate = 'STATEMENT'
        and fact_ref ~ '^[a-z][a-z0-9._:-]{0,127}(#[a-z][a-z0-9._:-]{0,127})?/[a-z][a-z0-9._:-]{0,127}$'));

create unique index knowledge_claim_fact_uk on knowledge_claim (campaign_id, fact_ref) where fact_ref is not null;

-- A claim never becomes the statement of another fact.
drop trigger knowledge_claim_frozen on knowledge_claim;
create trigger knowledge_claim_frozen before update on knowledge_claim
    for each row execute function reject_frozen_change('knowledge_claim_frozen', 'id', 'campaign_id', 'subject_ref',
        'predicate', 'object_ref', 'qualifier', 'property_value', 'statement', 'statement_locale', 'disclosure',
        'established_revision', 'established_world_time', 'established_event_sequence', 'supersedes', 'fact_ref');
