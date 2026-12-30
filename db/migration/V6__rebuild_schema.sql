-- Where the projector replays job.events from the start, to check that the read model can be rebuilt from events
-- alone: the same tables as read, compared with read row by row afterwards. Emptied at the start of every rebuild.
-- "like ... including all" copies columns, defaults, checks and keys as read has them now; a later migration that
-- changes a read table must change its rebuild twin too, or the rebuild fails on the mismatch.
create schema rebuild;

create table rebuild.job (like read.job including all);
create table rebuild.job_event (like read.job_event including all);
create table rebuild.consumer_offset (like read.consumer_offset including all);

grant usage on schema rebuild to tacho_projector;
grant select, insert, update, truncate on all tables in schema rebuild to tacho_projector;
