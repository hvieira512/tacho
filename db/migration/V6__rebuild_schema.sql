-- Where the projector replays job.events from the start, to check that the read model can be rebuilt from events
-- alone: the same tables as read, compared with read row by row afterwards. Emptied at the start of every rebuild.
-- "like ... including all" copies columns, defaults, checks and keys as read has them now; a later migration that
-- changes a read table must change its rebuild twin too, or the rebuild fails on the mismatch.
create schema rebuild;

create table rebuild.job (like read.job including all);
create table rebuild.job_event (like read.job_event including all);
create table rebuild.consumer_offset (like read.consumer_offset including all);

grant usage on schema rebuild to tacho_projector;
-- The same privileges as on the read twins, plus truncate to empty them before each rebuild.
grant select, insert, update, truncate on rebuild.job, rebuild.consumer_offset to tacho_projector;
grant select, insert, truncate on rebuild.job_event to tacho_projector;
