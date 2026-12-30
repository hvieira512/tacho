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

## Daily use

**Once.** Copy `.env.example` to `.env`, then add a VAPID key pair to it: `cd web && npm ci && npm run vapid-keys >> ../.env`. Keep that pair: new keys mean every phone has to turn alerts on again.

**Every day, on the laptop:**

1. `docker compose --profile app up --build -d`: the infrastructure and all five programs (poller, detector, projector, API, alerts).
2. `cd web && npm run serve`: the web app on http://127.0.0.1:5173, with `/api` passed to the API.
3. Plug the phone in (USB debugging on) and run `adb reverse tcp:5173 tcp:5173`. It lasts until the cable comes out or adb restarts; run it again after either.

**Once, on the phone:** open http://localhost:5173 in Chrome, menu → **Add to home screen** → **Install**. In the installed app, open Settings, tap **Turn on alerts on this phone** and allow notifications. Chrome works as it is. Brave needs **Use Google services for push messaging** turned on in its settings first (search its settings for "push messaging"), or the button fails: Android pushes go through Google's push service.

**What Today shows:** the matching jobs that were posted, changed, closed or reopened since the last visit, newest first. Opening it marks them seen. Jobs found on a board's first check aren't news and never show there; the full list of matching jobs is the Jobs screen. A push arrives when matching jobs appear, merged into one per merge window and held through quiet hours (both in Settings).

**When something looks wrong:**

- **A program stopped or is complaining:** `docker compose --profile app ps` shows which ones run; `docker compose logs --tail 100 <program>` says why. No program restarts by itself: fix the cause, then `docker compose --profile app start <program>`.
- **A board looks stuck or empty:** `docker compose logs poller` shows every board it failed to read, and why. A snapshot the detector couldn't use goes to the dead-letter topic, with the reason in its `tacho.error` header: `docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic dlq.board.snapshots --from-beginning --property print.headers=true --timeout-ms 5000`.
- **No pushes:** `docker compose logs alerts`. "Still waiting for the projector after N minutes" means the projector stopped. "No phone has turned alerts on" means the subscription is gone: turn alerts on again in Settings. A 403 usually means the VAPID keys changed after the phone subscribed. `me.alert_sent` lists every alert sent and why it matched.
- **The list disagrees with the jobs' history:** run the rebuild check below; it names every row that differs.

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

`./mvnw -Pe2e verify -pl e2e -am -Dtest=EndToEndTest -Dsurefire.failIfNoSpecifiedTests=false` starts Kafka and PostgreSQL in containers and the poller, detector, projector, API and alerts program in one JVM, against a fake Greenhouse board and a fake push service. It adds a job to the board and prints how long it took to reach `GET /api/jobs`. It drives a job through posted, changed, closed and reopened, rebuilds the read model from events and asserts it matches the live tables. And with a profile and a phone subscription saved through the API, it adds a matching and a non-matching job and checks that exactly one push arrives, signed with VAPID and decryptable with the phone's keys, and no second one within another merge window; it prints the time from the board change to the push. It is left out of the plain `./mvnw verify`.
