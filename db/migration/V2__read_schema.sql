-- What the screens read: the current picture of every job, rebuilt from job.events by the projector.
-- No foreign keys to ref: this is a copy derived from the log, and the log is the truth.
create schema read;

create table read.job (
    job_id        text primary key,
    board_id      text not null,
    company_id    text not null,
    title         text not null,
    url           text not null,
    locations     text[] not null,
    work_mode     text not null,
    -- The site's own date exactly as sent; posted_at is what the screens sort by.
    source_date   text,
    posted_at     timestamptz not null,
    first_seen_at timestamptz not null,
    origin        text not null check (origin in ('posted', 'discovered')),
    status        text not null default 'open' check (status in ('open', 'closed')),
    -- The version of the last event applied, so a repeat is ignored and a gap is noticed.
    version       int not null
);

-- Where the projector is in each partition, saved in the same transaction as the rows it wrote.
create table read.consumer_offset (
    topic       text not null,
    partition   int not null,
    next_offset bigint not null,
    primary key (topic, partition)
);

-- The password comes from PROJECTOR_DB_PASSWORD and is pasted into the SQL as is, so it must not contain '.
-- It is set once, when this migration runs: changing .env later does not change the role (use alter role).
create role tacho_projector login password '${projector_password}';
grant usage on schema read to tacho_projector;
grant select, insert, update on read.job, read.consumer_offset to tacho_projector;
