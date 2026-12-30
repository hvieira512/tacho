-- The poller only needs to know which boards to read, so it may read ref and nothing else.
-- The password is a Flyway placeholder filled from POLLER_DB_PASSWORD, so it never sits in git.
-- It is set once, when this migration runs: changing it later means an ALTER ROLE by hand.
create role tacho_poller login password '${poller_password}';
grant usage on schema ref to tacho_poller;
grant select on all tables in schema ref to tacho_poller;
