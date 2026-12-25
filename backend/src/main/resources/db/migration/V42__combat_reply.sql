-- P12.4-C.1: at most one generated reply per committed speech or declared action of a fight (docs/21 section 15d,
-- docs/adr/0069).
--
-- Presentation only: no event, receipt, rule, memory or narration context reads this table, and losing a row only means that
-- nobody answers. A row is queued after its operation committed, sent at most once, and ends SHOWN with the validated lines or
-- SILENT with a private reason. A restart ends a RUNNING row without sending it again.
--
-- detail is a fixed diagnostic code, never output text. No prompt is stored. The lines are plain text written by a runtime and
-- attributed to the participant of the trusted context, never to a name the runtime gave.
--
-- Like runtime_image_job (V38) and encounter_plan (V41) the table has no foreign key and no identity column, so no campaign row
-- depends on it and a campaign restore can leave it out.
create table combat_reply (
    operation_id        uuid        primary key,
    adventure_id        uuid        not null,
    campaign_id         uuid        not null,
    campaign_generation bigint      not null check (campaign_generation >= 0),
    committed_revision  bigint      not null check (committed_revision >= 1),
    encounter_id        uuid        not null,
    participant_id      text        not null check (char_length(participant_id) between 1 and 128),
    -- The operation's last event, after which a chat shows the reply.
    after_sequence      bigint      not null check (after_sequence >= 1),
    status              text        not null check (status in ('QUEUED', 'RUNNING', 'SHOWN', 'SILENT')),
    -- The process instance that asks; only that instance may end the row while it lives.
    runner_id           uuid,
    cause               text        check (cause in ('REPLY_INVALID', 'PROVIDER_UNAVAILABLE', 'INTERRUPTED', 'STALE')),
    detail              text        check (detail ~ '^[a-z][A-Za-z0-9-]{0,63}$'),
    locale              text        check (locale in ('en', 'it')),
    speaker_name        text        check (char_length(speaker_name) between 1 and 120),
    speech              text        check (char_length(speech) between 1 and 300),
    narration           text        check (char_length(narration) between 1 and 300),
    template_hash       text        check (template_hash ~ '^[0-9a-f]{64}$'),
    runtime             text        check (char_length(runtime) between 1 and 64),
    model               text        check (char_length(model) between 1 and 128),
    effort              text        check (char_length(effort) between 1 and 32),
    created_at          timestamptz not null,
    started_at          timestamptz,
    settled_at          timestamptz,
    constraint combat_reply_open_ck check ((status in ('QUEUED', 'RUNNING')) = (settled_at is null)),
    constraint combat_reply_runner_ck check (status <> 'RUNNING' or (runner_id is not null and started_at is not null)),
    constraint combat_reply_silent_ck check ((status = 'SILENT') = (cause is not null) and (cause is null) = (detail is null)),
    -- Exactly a shown row holds a line, with its language, its speaker and the template it was accepted under.
    constraint combat_reply_shown_ck check ((status = 'SHOWN') = (speech is not null or narration is not null)
        and (status = 'SHOWN') = (locale is not null) and (locale is null) = (speaker_name is null)
        and (locale is null) = (template_hash is null))
);
create index combat_reply_encounter_idx on combat_reply (campaign_id, encounter_id, after_sequence);
create index combat_reply_open_idx on combat_reply (created_at, operation_id) where status in ('QUEUED', 'RUNNING');
