-- Hugo's own data. The API is its only writer, as the projector is read's.
create schema me;

-- The one profile: the filters that decide which jobs match, plus the settings the alerts will read.
-- Matching is worked out when jobs are read, never stored, so a save here re-sorts every job at once.
create table me.profile (
    -- Always true, so the table can never hold a second row.
    id                   boolean primary key default true check (id),
    -- An empty list is no filter: every job passes it.
    title_keywords       text[] not null,
    excluded_keywords    text[] not null,
    work_modes           text[] not null check (work_modes <@ array['remote', 'hybrid', 'onsite']),
    places               text[] not null,
    -- Muted companies still show and still match; they only never alert (milestone 3's alerts).
    muted_company_ids    text[] not null,
    -- Europe/Lisbon wall-clock times; a start after the end runs over midnight.
    quiet_hours_start    time not null,
    quiet_hours_end      time not null,
    merge_window_minutes int not null check (merge_window_minutes between 0 and 1440),
    -- Goes up by one on every save; a save based on an older version is refused.
    version              int not null
);

-- A sensible default, edited in Settings: software roles in Portugal or remote. Places match whole words, so the
-- towns are listed as well as the country. "Remote" matches only a location that is just "Remote": a remote job
-- listed for another country ("Brazil (Remote)") usually requires living there.
insert into me.profile (title_keywords, excluded_keywords, work_modes, places, muted_company_ids,
                        quiet_hours_start, quiet_hours_end, merge_window_minutes, version)
values (array['engineer', 'developer', 'software', 'backend', 'back end', 'full stack', 'fullstack', 'devops',
              'data engineer', 'programador', 'programadora', 'desenvolvedor', 'desenvolvedora', 'engenheiro',
              'engenheira'],
        array[]::text[],
        array['remote', 'hybrid', 'onsite'],
        array['Portugal', 'Remote', 'EU', 'Europe', 'Lisboa', 'Lisbon', 'Porto', 'Braga', 'Viana do Castelo', 'Aveiro', 'Coimbra'],
        array[]::text[],
        '23:00', '08:00', 10, 1);

grant usage on schema me to tacho_api;
-- Update only: the row exists from here on, and nothing inserts or deletes it.
grant select, update on me.profile to tacho_api;
