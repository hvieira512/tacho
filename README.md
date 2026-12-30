# Tacho

A personal job radar: it watches public career-site feeds and tells me when a matching job appears.

Work in progress.

To build, point `JAVA_HOME` at a Java 21 JDK (for example `export JAVA_HOME=/opt/homebrew/opt/openjdk@21`) and run `./mvnw verify`.

## Running it

Copy `.env.example` to `.env` first; every command below reads it.

- `docker compose up` runs only the infrastructure: PostgreSQL, the migrations, Kafka and its topics.
- `docker compose --profile app up --build` runs the programs on top: poller, detector, projector, the API on http://127.0.0.1:8080, and the alerts program, which needs a VAPID key pair in `.env` first (`cd web && npm run vapid-keys >> ../.env`). The poller reads the real boards, ten minutes after it starts and every ten minutes after that. Run one stack only: two pollers would read every board twice as often.
- The web app runs outside Docker: `cd web && npm ci && npm run dev`, which proxies `/api` to the API (see `web/README.md`).
- On the phone, Tacho is installed from the laptop over USB: `cd web && npm run serve`, then `adb reverse tcp:5173 tcp:5173` (see `web/README.md`).

To run one program from the laptop instead, against `docker compose up`: `./mvnw -pl poller -am package -DskipTests && set -a && . ./.env && set +a && java -jar poller/target/poller-0.1.0-SNAPSHOT-exec.jar`.

## Rebuilding the read model from events

The read tables (`read.job`, `read.job_event`) are disposable: everything in them comes from `job.events`. To check that, the projector can replay every event into the `rebuild` schema and compare it row by row with `read`. Start everything with `docker compose --profile app up --build` first, so the images know the `rebuild` argument and migration V6 has run. Then:

```sh
docker compose --profile app stop detector     # the only writer of job.events: no new events from here on
sleep 10                                        # let the live projector catch up on what is already there
docker compose --profile app run --rm projector rebuild
echo $?                                         # 0: they match; 1: the log lists every row found on one side only
docker compose --profile app start detector
```

An event that lands between the live projector and the rebuild would show up as a difference that isn't one, hence stopping the detector.

It logs the row count of each table when they match. The live tables are never touched; rerunning it empties `rebuild` first.

## Alerts

The alerts program reads `job.events` with its own saved positions (`me.alert_offset`), waits for the projector to pass each event, and holds the jobs that match the profile in `me.alert_pending`. Held alerts go out as one push per merge window, never during quiet hours (Europe/Lisbon). Every push is recorded in `me.alert_sent` by event id before it goes out, so a restart never pushes twice. The phone turns alerts on from the web app (see `web/README.md`).

It stops, rather than guess, if a job it should alert on isn't in `read` (`docker compose logs alerts` says which). No program has a restart policy: fix the cause and `docker compose --profile app start alerts`. To reset it, so it starts again from the newest event and never pushes old ones:

```sh
docker compose --profile app stop alerts
docker compose exec postgres psql -U tacho -d tacho -c 'delete from me.alert_offset; delete from me.alert_pending'
docker compose --profile app start alerts
```

## The end-to-end test

`./mvnw -Pe2e verify -pl e2e -am -Dtest=EndToEndTest -Dsurefire.failIfNoSpecifiedTests=false` starts Kafka and PostgreSQL in containers and the poller, detector, projector and API in one JVM (the alerts program has its own test, `AlertsTest`, until PR 19 adds it here), adds a job to a fake Greenhouse board and prints how long it took to reach `GET /api/jobs`. It also drives a job through posted, changed, closed and reopened, rebuilds the read model from events and asserts it matches the live tables. It is left out of the plain `./mvnw verify`.
