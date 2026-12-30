-- When each event row was written. Today's cursor needs it: detected_at is when the board was polled, and one
-- board's events can reach the projector out of order across partitions, so "detected after the last visit" can
-- miss a row written after the visit. The projector writes in one thread, so a row written later is stamped later.
-- Not derived from the events, so the rebuild comparison leaves it out, and a table reset restamps every row.
alter table read.job_event add column recorded_at timestamptz not null default clock_timestamp();
alter table rebuild.job_event add column recorded_at timestamptz not null default clock_timestamp();

-- Where the Today screen starts: event rows recorded after this are new to Hugo. Null until the first visit.
-- Not covered by the profile's version: marking Today seen must not make an open Settings form's save fail.
alter table me.profile add column last_visit_at timestamptz;
