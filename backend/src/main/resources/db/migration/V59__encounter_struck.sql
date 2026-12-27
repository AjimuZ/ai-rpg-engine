-- P22.16-B: how often each participant of a fight has been struck at in the round in progress (docs/11 sections 6 and 12, ADR 0109).
--
-- The opponents of a fight entered under combat revision 2 or later share their strikes out, and one round spans several
-- commands, so the count is stored with the participant's other tactical facts. The scheduler sets it back to zero when a round
-- opens. A fight frozen earlier keeps zero, because its rules never count.
--
-- The operational checkpoint (V32) does not list the count: it lists the row version, which changes with it.

alter table encounter_participant
    add column struck integer not null default 0 check (struck >= 0);
