-- P13.2-C.3: one row per finished encounter preparation (docs/12 section 3, docs/adr/0065): the fight ENGAGE may enter by
-- its plan identity, or the fact that no fight suited the player.
--
-- A row never changes and is useful only at the campaign revision and recovery generation it was made for. The definition
-- itself is not stored: entry freezes the encounter again from committed facts and compares definition_hash, so a plan can
-- never put a stale fight into play. placements is null for an authored template used unchanged, because an authored
-- opponent may start where a composition may not put one.
--
-- cause, detail and threat_cost are private diagnostics and never reach the player (docs/adr/0042). No runtime text is
-- stored: a composition is a template with declared participants and zones.
--
-- Like asset_association (V37) and runtime_image_job (V38) the table has no foreign key, so no campaign row depends on it.
create table encounter_plan (
    id                  uuid        primary key,
    campaign_id         uuid        not null,
    campaign_generation bigint      not null check (campaign_generation >= 0),
    source_revision     bigint      not null check (source_revision >= 0),
    job_id              uuid        not null unique,
    snapshot_hash       text        check (snapshot_hash ~ '^[0-9a-f]{64}$'),
    difficulty          text        not null check (difficulty in ('gentle', 'standard', 'hard', 'severe')),
    outcome             text        not null check (outcome in ('PROPOSED', 'AUTHORED', 'NONE')),
    cause               text        check (cause in ('PROPOSAL_INVALID', 'PROVIDER_UNAVAILABLE', 'INTERRUPTED')),
    detail              text        check (detail ~ '^[a-z][A-Za-z0-9-]{0,63}$'),
    encounter_id        uuid        unique,
    template_id         text        check (char_length(template_id) between 1 and 256),
    placements          jsonb       check (jsonb_typeof(placements) = 'array'),
    threat_cost         integer     check (threat_cost >= 0),
    definition_hash     text        check (definition_hash ~ '^[0-9a-f]{64}$'),
    created_at          timestamptz not null,
    -- A fight has its identity, template, cost, definition and snapshot; no fight has none of the first four.
    constraint encounter_plan_fight_ck check ((outcome = 'NONE') = (encounter_id is null)
        and (encounter_id is null) = (template_id is null) and (encounter_id is null) = (threat_cost is null)
        and (encounter_id is null) = (definition_hash is null) and (encounter_id is null or snapshot_hash is not null)),
    -- Only a composition the runtime proposed has placements, and only everything else says why there is none.
    constraint encounter_plan_source_ck check ((outcome = 'PROPOSED') = (placements is not null)
        and (outcome = 'PROPOSED') = (cause is null) and (cause is null) = (detail is null))
);
create index encounter_plan_current_idx on encounter_plan (campaign_id, campaign_generation, source_revision);
create trigger encounter_plan_immutable before update or delete on encounter_plan
    for each row execute function reject_mutation();
