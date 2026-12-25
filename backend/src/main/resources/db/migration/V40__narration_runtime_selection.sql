-- P20.3: the narration runtime this installation last ran with, and the audit trail of its changes
-- (docs/adr/0020, decision 4).
--
-- The engine compares its setting with the recorded runtime at every start that has one. A difference is recorded here
-- with both runtimes and versions. Neither table is canonical world state. They hold names, versions and times only:
-- never an account, a credential, a path, a model or a prompt. No row is seeded, so an upgraded installation records its
-- runtime at the next start. Identifiers are supplied by the engine, because a campaign restore refuses identity columns
-- it does not know (V38).

create table inference_runtime_selection (
    id              smallint    primary key check (id = 1),
    runtime         text        not null check (runtime in ('codex', 'claude')),
    runtime_version text        not null check (runtime_version ~ '^[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}$'),
    billing_mode    text        not null check (billing_mode in ('subscription', 'api-key')),
    selected_at     timestamptz not null,
    row_version     bigint      not null default 0 check (row_version >= 0),
    constraint inference_runtime_selection_billing_ck check (runtime = 'claude' or billing_mode = 'subscription')
);
create trigger inference_runtime_selection_row_version before update on inference_runtime_selection
    for each row execute function require_row_version_step();

-- One immutable row per change. previous_* is null only for the first runtime of an installation that never recorded one.
create table inference_runtime_change (
    id               uuid        primary key,
    previous_runtime text        check (previous_runtime in ('codex', 'claude')),
    previous_version text        check (previous_version ~ '^[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}$'),
    runtime          text        not null check (runtime in ('codex', 'claude')),
    runtime_version  text        not null check (runtime_version ~ '^[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}$'),
    billing_mode     text        not null check (billing_mode in ('subscription', 'api-key')),
    changed_at       timestamptz not null,
    constraint inference_runtime_change_previous_ck check ((previous_runtime is null) = (previous_version is null)),
    constraint inference_runtime_change_billing_ck check (runtime = 'claude' or billing_mode = 'subscription')
);
create index inference_runtime_change_time_idx on inference_runtime_change (changed_at desc);
create trigger inference_runtime_change_immutable before update or delete on inference_runtime_change
    for each row execute function reject_mutation();
