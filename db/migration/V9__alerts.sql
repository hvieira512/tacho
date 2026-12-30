-- The alerts consumer: it reads job.events, waits for the projector, and pushes matching jobs to the phone.

-- The browser's push address, one row per device. The API writes it when a phone turns alerts on; the alerts
-- consumer deletes a row only when the push service answers that the address is gone (404 or 410).
create table me.push_subscription (
    endpoint   text primary key,
    -- The browser's keys, base64url, which encrypt each push for that browser alone.
    p256dh     text not null,
    auth       text not null,
    created_at timestamptz not null default now()
);

-- Alerts held for quiet hours or the merge window; they survive a restart. The title is copied in, so a push
-- never depends on read.job, which may be mid-rebuild when the push goes out.
create table me.alert_pending (
    event_id        text primary key,
    job_id          text not null,
    -- Muting is checked again when sending, so a company muted while its alert waits never alerts.
    company_id      text not null,
    title           text not null,
    reasons         text[] not null,
    profile_version int not null,
    created_at      timestamptz not null
);

-- Every alert ever pushed, by event id. A pending alert moves here, in one transaction, before its push goes out.
create table me.alert_sent (
    event_id        text primary key,
    job_id          text not null,
    sent_at         timestamptz not null,
    reasons         text[] not null,
    profile_version int not null
);

-- Where the alerts consumer is in each partition of job.events, saved in the same transaction as the alerts it
-- wrote. Its own table, not read.consumer_offset: read is the projector's and is emptied by a rebuild.
-- Deleting these rows resets the consumer: it starts again from the newest event, never from the oldest.
create table me.alert_offset (
    topic       text not null,
    partition   int not null,
    next_offset bigint not null,
    primary key (topic, partition)
);

-- The password comes from ALERTS_DB_PASSWORD and is pasted into the SQL as is, so it must not contain '.
-- It is set once, when this migration runs: changing .env later does not change the role (use alter role).
create role tacho_alerts login password '${alerts_password}';
grant usage on schema read, me to tacho_alerts;
-- read: the job's current facts, its close time for the 24-hour reopen rule, and how far the projector got.
grant select on read.job, read.job_event, read.consumer_offset to tacho_alerts;
grant select on me.profile to tacho_alerts;
grant select, insert, delete on me.alert_pending to tacho_alerts;
grant select, insert on me.alert_sent to tacho_alerts;
grant select, insert, update on me.alert_offset to tacho_alerts;
grant select, delete on me.push_subscription to tacho_alerts;

-- The API saves the subscription a browser sends (saving the same endpoint again replaces its keys), and deletes it
-- when the phone turns alerts off.
grant select, insert, update, delete on me.push_subscription to tacho_api;
