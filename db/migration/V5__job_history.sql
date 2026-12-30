-- A job's history: when it closed, and every event applied to it, so the screens can show a timeline.
alter table read.job add column closed_at timestamptz;

-- Append-only: one row per event the projector applied, written in the same transaction as read.job and the offset.
create table read.job_event (
    job_id      text not null,
    -- The job's version after this event; one row per version, so a resent event can't be recorded twice.
    version     int not null,
    type        text not null,
    detected_at timestamptz not null,
    -- Short English text for the timeline, e.g. 'title changed' or 'closed: vanished'.
    summary     text not null,
    primary key (job_id, version)
);

grant select, insert on read.job_event to tacho_projector;
grant select on read.job_event to tacho_api;
