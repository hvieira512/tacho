-- Where the Today screen starts: events detected after this are new to Hugo. Null until the first visit.
-- Not covered by the profile's version: marking Today seen must not make an open Settings form's save fail.
alter table me.profile add column last_visit_at timestamptz;
