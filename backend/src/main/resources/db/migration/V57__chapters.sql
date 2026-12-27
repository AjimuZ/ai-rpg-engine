-- P22.13-C: chapters and books above the continuity summaries (docs/08 section 8, docs/adr/0106).
--
-- A chapter retells consecutive summaries and a book consecutive chapters. Both are rows of memory_summary, so one rule says of all three
-- when they are stale. Their events, sources and entities are those of all their parts together, which is why they may be many more.

alter table memory_summary_job
    add column kind text not null default 'CONTINUITY',
    add constraint memory_summary_job_kind_check check (kind in ('CONTINUITY', 'CHAPTER', 'BOOK')),
    add constraint memory_summary_job_kind_audience_ck check (kind = 'CONTINUITY' or audience = 'public');

-- What a job writes is fixed when it is asked for, like its range.
drop trigger memory_summary_job_frozen on memory_summary_job;
create trigger memory_summary_job_frozen before update on memory_summary_job
    for each row execute function reject_frozen_change('memory_summary_job_frozen', 'id', 'adventure_id',
        'campaign_id', 'campaign_generation', 'audience', 'kind', 'range_from', 'range_to', 'max_attempts', 'created_at');

alter table memory_summary
    drop constraint memory_summary_kind_check,
    drop constraint memory_summary_covered_events_check,
    drop constraint memory_summary_sources_check,
    drop constraint memory_summary_entity_refs_check,
    add constraint memory_summary_kind_check check (kind in ('CONTINUITY', 'CHAPTER', 'BOOK')),
    add constraint memory_summary_kind_audience_ck check (kind = 'CONTINUITY' or audience = 'public'),
    add constraint memory_summary_covered_events_check check (array_ndims(covered_events) = 1
        and cardinality(covered_events) between 1 and case kind when 'CONTINUITY' then 64 else 4096 end),
    add constraint memory_summary_sources_check check (jsonb_typeof(sources) = 'array'
        and octet_length(sources::text) <= case kind when 'CONTINUITY' then 32768 else 1048576 end),
    add constraint memory_summary_entity_refs_check check (jsonb_typeof(entity_refs) = 'array'
        and octet_length(entity_refs::text) <= case kind when 'CONTINUITY' then 16384 else 524288 end);
