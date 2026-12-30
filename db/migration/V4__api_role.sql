-- The API only reads: open jobs from read.job and the company names they point to.
-- The password comes from API_DB_PASSWORD and is pasted into the SQL as is, so it must not contain '.
-- It is set once, when this migration runs: changing .env later does not change the role (use alter role).
create role tacho_api login password '${api_password}';
grant usage on schema read, ref to tacho_api;
grant select on read.job, ref.company to tacho_api;
