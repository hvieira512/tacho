# Decisions

Choices that shape Tacho, each with why it was made and what was turned down. Newest last. A decision is changed by adding a new entry, not by editing an old one.

## 2026-12-30: Message schemas are files in git, not a registry server

**Decision.** Every message shape is a JSON Schema file in `schemas/`, with sample messages beside it. CI checks the samples against the schemas and the Java records.

**Why.** One person, one repository, a handful of message types. Files in git are reviewed in the same pull request as the code that uses them, and the Go poller can read the same files later.

**Rejected.** A schema registry server (Confluent or Apicurio): another service to run and keep up, for checks a test already does.

## 2026-12-30: Jackson for JSON

**Decision.** Jackson 3 (`tools.jackson`) reads and writes events. It is the only dependency of the `events` module.

**Why.** It is the Java standard, it handles records and `java.time` out of the box (the sealed snapshot needs two annotations), and Spring Boot 4 uses it, so the later modules need nothing else.

**Rejected.** Gson (no `java.time` support without adapters); Jackson 2 (Spring Boot 4 and the schema validator have moved to 3).

## 2026-12-30: Optional wire fields may be null only inside `events`

**Decision.** A field that may be missing on the wire, such as `sourceDate`, is a nullable field in the `events` records. `domain` turns it into an `Optional` or a definite value and never holds a null.

**Why.** The records mirror the wire exactly, which keeps round-trips honest and the mapping obvious. The null stays at the edge where it arrives.

**Rejected.** `Optional` fields in the records: not meant for fields, and clumsy to serialise.

## 2026-12-30: Only `job.posted` and `board.snapshot` schemas in milestone 1

**Decision.** Milestone 1 defines just these two messages. The other job events (`changed`, `closed`, `reopened`, …) and board events come in milestone 2.

**Why.** Milestone 1 only needs to see new jobs arrive. Schemas written before their code are guesses, and every guess becomes a compatibility promise once events are stored forever.

**Rejected.** Writing every event schema from the domain doc now.

## 2026-12-30: A description fingerprint, but no raw text, in milestone 1

**Decision.** The poller sends a hash of the normalised description (`descriptionFingerprint`) and never the text itself.

**Why.** The fingerprint is enough to notice that a description changed. Keeping the text needs the per-job encryption ("the vault") from the domain doc, which is a project of its own; until it exists, not storing the text is the safe default.

**Rejected.** Sending plain text now and encrypting later: anything written to a log kept forever can't be taken back.

## 2026-12-30: Records check required fields; `type` and `schema` are not checked on read

**Decision.** The records in `events` reject a missing required field with a clear error when they are built, including when Jackson reads them. `JobPosted` writes `type` and `schema` but doesn't check them on read: each topic carries one kind of message today, so a wrong one can't arrive by accident.

**Why.** Fail fast at the boundary instead of a null three programs later. Checking `type` waits until a topic carries more than one event type (milestone 2), when reading dispatches on it anyway.

**Rejected.** Validating every message against its JSON Schema at runtime: slower, and the records already enforce what the code relies on.

## 2026-12-30: Full snapshots carry the company

**Decision.** `board.snapshot.v1` gains an optional `companyId` on full snapshots. The poller fills it from its board list; the detector copies it into each event and sends a full snapshot without it to the dead-letter topic.

**Why.** Every job event names its company, and only `ref.board` knows which company a board belongs to. The poller already reads that table, so the snapshot is the natural place: the detector stays a pure function of what it reads from Kafka. The field is optional only because version 1 was already published and the rule is to add optional fields only.

**Rejected.** The detector looking companies up in PostgreSQL: a database connection, a role and a second source of truth for a program that otherwise only speaks Kafka. Deriving it from the board id: `teamtailor:criticaltechworks` belongs to `critical-techworks`, so the two don't always match.

## 2026-12-30: The detector remembers every job id a board ever had

**Decision.** The detector's state per board (`board.state.v1`) is the sorted list of every job id seen on it, plus `baselined`: whether a complete snapshot has been seen. A job that vanishes stays in the list. Until the board is baselined, new ids are `job.discovered`, not `job.posted`.

**Why.** Milestone 1 only posts and discovers. Keeping vanished jobs means one that disappears for a check and comes back is not posted a second time; milestone 2 turns that case into `job.reopened` and adds what it needs for closing (last seen, facts) to the state then.

`baselined` exists because a first check can be incomplete (a page failed). The jobs it missed were already on the board; without the flag they would show up on the next complete check as a burst of `job.posted` alerts for old jobs.

**Rejected.** Storing each job's facts now: nothing reads them until changes are detected in milestone 2.

## 2026-12-30: An "unchanged" marker for a board never seen is a dead letter

**Decision.** If the first snapshot the detector ever gets for a board is an "unchanged" marker, it goes to `dlq.board.snapshots` instead of being treated as an empty board.

**Why.** The marker says "same as before", and there is no before. Treating it as an empty board would make every job on the next full snapshot look newly posted, and alert for all of them. The poller sends a full snapshot at least daily and after every restart, so the board catches up on its own.

## 2026-12-30: Event ids hash a length-prefixed list of the event's content

**Decision.** `eventId` is `sha256:` plus the SHA-256 (hex) of job id, type, snapshot id, site date and each fact, each written as `length:value;`. Built in `domain` with the JDK only.

**Why.** The same event computed twice, after a retry or a replay, gets the same id, so readers can drop repeats. Length prefixes mean no title or link, whatever characters it holds, can make two different events hash the same text. Hashing JSON would need Jackson in `domain`, and JSON key order is not something to bet ids on.

## 2026-12-30: `job.events` carries two event types from milestone 1

**Decision.** `job.posted` and `job.discovered` share `job.events`, as the domain doc says. They share a sealed `JobEvent` interface in `events`, used for writing. Reading the topic by `type` is left to its first reader, the projector.

**Why.** This updates the earlier entry that said each topic carries one kind of message until milestone 2: `job.discovered` arrives with the detector. The detector only writes events, so dispatching on `type` when reading belongs with the code that reads.

## 2026-12-30: The detector's topology works on bytes and reads JSON itself

**Decision.** The Kafka Streams topology reads and writes raw bytes, and the processor turns them into records with Jackson. A snapshot that can't be read, whose key isn't its `boardId`, or that the rule rejects, is forwarded unchanged to `dlq.board.snapshots` with the reason in a `tacho.error` header. A stored board state that can't be read is not the snapshot's fault: it throws and stops the detector.

**Why.** Catching in the processor covers every kind of bad snapshot, keeps the original bytes for the dead letter, and needs no custom serde or exception handler. Both sinks hang off the one processor, which picks one by name. The key must match because it picks the partition, and so the store that holds the board; a mismatch would split one board's memory in two. A broken state is our bug, and dead-lettering every snapshot of that board would hide it.

**Rejected.** A `DeserializationExceptionHandler`: it catches only unreadable bytes, not snapshots the rule rejects, so a second dead-letter path would still be needed.

## 2026-12-30: Topics are made by one job; the detector only reads and writes them

**Decision.** `board.snapshots`, `job.events` and `dlq.board.snapshots` are created by the `topics` job in Docker Compose (PR 4), and broker auto-creation is off. The detector creates none of them and has no `NewTopic` beans. `dlq.board.snapshots` takes 8 MB messages, like the snapshots it holds, and keeps them 30 days. Only Kafka Streams' own internal topics (the state changelog) are made by the detector, with the settings in its code.

**Why.** One place says how every topic is partitioned and kept, so a typo in a topic name fails loudly instead of creating a stray topic with default settings.

## 2026-12-30: Exactly-once on one broker, and readers use `read_committed`

**Decision.** The detector runs with `processing.guarantee=exactly_once_v2`. On the single milestone 1 broker, that needs `transaction.state.log.replication.factor=1` and `transaction.state.log.min.isr=1` (set by PR 4's compose file), or transactions never start. Every reader of `job.events` uses `isolation.level=read_committed`.

**Why.** Exactly-once only holds end to end if readers skip events from transactions that were aborted; with the default `read_uncommitted`, a crash mid-transaction could still show a reader events that officially never happened.

## 2026-12-30: The web app pins TypeScript 5.9.3, not 7

**Decision.** `web/` uses TypeScript 5.9.3.

**Why.** `openapi-typescript` 7.13.0, which generates the page's types from `openapi.yaml`, declares the peer dependency `typescript ^5.x` and uses the TypeScript JavaScript API that TypeScript 7 dropped.

**Rejected.** TypeScript 7 now: the type generation would break. Revisit when `openapi-typescript` supports TypeScript 7.

## 2026-12-30: OkHttp for the HTTP client

**Decision.** `PoliteHttpClient` in `readers` is built on OkHttp (`okhttp-jvm` 5.5.1). Its `Dns` hook returns only addresses that pass the private-address check, and OkHttp connects only to what that hook returns. Address literals skip the hook in OkHttp, so the client checks those itself; system proxies are turned off because a proxy would resolve the host out of reach of the check.

**Why.** A guard against requests to internal addresses (SSRF) is only real if the address checked is the address used. Checking a name and then letting the library resolve it again leaves a gap a changing DNS answer can slip through. OkHttp's hook closes it in a few lines.

**Rejected.** The JDK `HttpClient`: it has no hook for name resolution, so pinning the checked address means fighting it (custom sockets or rewriting URLs to IPs, which breaks TLS name checks).

## 2026-12-30: How the readers behave at the edges

**Decision.**
- *Incomplete* means the board answered with its feed, but not a list we can trust to be whole (`meta.total` disagreeing, a job without an id, title or web link). It carries the jobs that could be read, which may post and change jobs but never close one, as the domain doc says. *Failed* means no usable answer: refused, unreachable, an error status, or a 200 that isn't the feed (an HTML page, other JSON), since nothing in it can be trusted.
- The last ETag is kept in memory, per board, and only after a complete read, so a 304 always means "same as a list we trusted". After a restart the first read is a full one.
- A host's `Retry-After` is honoured by refusing calls to that host until then, not by sleeping a thread; the poller tries again on its next round. Only the short gap between calls is slept.
- robots.txt: a 4xx allows everything; a 5xx or no answer fails the read and isn't cached (RFC 9309).
- The description fingerprint is `sha256:` plus the hex hash, matching the samples in `schemas/`. Link targets count towards it, so a changed apply link shows up; tags, tracking parameters (`utm_*`, `gh_src`, `gclid`, `fbclid`) and spacing don't.

**Why.** Each keeps "no jobs" apart from "couldn't tell", and keeps Tacho a polite guest without blocking threads for minutes.

**Rejected.** Sleeping through `Retry-After` (could hold a thread for an hour); storing ETags in the database (YAGNI: a full read after a restart is wanted anyway).

## 2026-12-30: The projector keeps its Kafka position in PostgreSQL

**Decision.** The projector saves the next offset of each partition in `read.consumer_offset`, in the same database transaction as the rows it writes. On start it seeks every partition to the saved offset (0 if none). Kafka keeps no position for it: no consumer group, `enable.auto.commit=false`, and `auto.offset.reset=none` so a saved position that no longer exists fails loudly instead of jumping ahead.

**Why.** The rows and the position commit or roll back together, so they can never disagree: a crash at any moment means an event is either fully applied and passed, or not applied and read again. The version guard on top makes a resent event harmless, and stops the projector on a gap rather than skip an event. Only a version gap or an unreadable message (not JSON, or a required field missing) stops it: only our detector writes `job.events`, so either is our bug. An event of a type it doesn't know is logged as a warning and passed, its offset saved like any other.

**Rejected.** Committing offsets to Kafka after the database write: a crash between the two applies an event twice, and before it, the projector relies on the guard alone.

## 2026-12-30: A plain `KafkaConsumer` for the projector, not Spring Kafka

**Decision.** The projector uses `KafkaConsumer` from `kafka-clients` directly: `assign` every partition, `seek` to the saved offset, `poll` in a loop. Spring Boot supplies only the database side (JPA, transactions).

**Why.** Seeking from our own table is three calls on a plain consumer. Spring Kafka is built around consumer groups and committing to Kafka; doing manual assignment and seeking through it means a listener container, a seek callback and settings to turn its own offset handling off, which is more to learn and more to get wrong for the same result.

**Rejected.** Spring Kafka with `ConsumerSeekAware`: more framework for one topic and one loop.

## 2026-12-30: When a job was posted

**Decision.** `read.job.posted_at` is the site's own date when the event has one, else `detectedAt`, when Tacho first saw the job. A site date with a time is used as is; a plain date means the start of that day in Europe/Lisbon. A date in any other form falls back to `detectedAt` with a warning. The site's date is also kept exactly as sent in `source_date`.

**Why.** The screens sort by one moment per job. The site knows best when it published; Tacho's first sighting is the honest fallback. Lisbon because that is where the user reads the dates.

**Rejected.** Always using `detectedAt`: on a board's first check every old job would look brand new. Stopping on an unreadable date: one odd date from one site would halt the whole read model.

## 2026-12-30: Kafka runs as one KRaft node; topics come from a one-shot job

**Decision.** Docker Compose runs `apache/kafka:4.4.0` as a single node that is both broker and controller (KRaft, no ZooKeeper), listening only on 127.0.0.1. Automatic topic creation is off. A one-shot `topics` container creates every topic with `kafka-topics.sh --create --if-not-exists`, the way `migrate` creates tables:

| Topic | Key | Partitions | Kept | Max message |
|---|---|---|---|---|
| `board.snapshots` | board id | 6 | 90 days | 8 MB |
| `job.events` | job id | 6 | forever | 8 MB |
| `dlq.board.snapshots` | board id | 1 | 30 days | 8 MB |

All use zstd. The transaction and offsets topics have a replication factor of 1, which a single node needs for the detector's exactly-once.

**Why.** A topic created by a typo is a silent bug: the program writes into a topic nobody reads. One job that owns every topic is the single place to read their settings. The dead-letter topic is looked at by hand, so one partition is enough.

**Rejected.** Each program declaring its own topics (settings scattered, and the first program to start wins); the Bitnami image (no longer published freely). `--if-not-exists` never changes a topic that exists, so a later settings change is done by hand with `kafka-configs.sh` and logged here.

## 2026-12-30: The poller reads `ref.board` with `JdbcClient`, as its own read-only role

**Decision.** The poller loads the active boards with one SQL query through Spring's `JdbcClient`, mapped straight into a record. It connects as `tacho_poller`, created by `V3__poller_role.sql`, which may only read `ref`. The password reaches the migration as the Flyway placeholder `poller_password`, from `POLLER_DB_PASSWORD` in `.env`.

**Why.** One read-only query doesn't need entities, a session or dirty checking. A role that can only read `ref` means a bug in the poller can't touch anything else.

**Rejected.** JPA here (the projector is where entities earn their keep); connecting as the owner role (far more power than needed). The password is set only when the migration first runs: changing it later is an `ALTER ROLE` by hand.

## 2026-12-30: How the poller decides between a full snapshot and an unchanged marker

**Decision.**
- It remembers, in memory, the last complete full snapshot it actually got onto Kafka for each board: its id, time and jobs.
- A complete read sends an unchanged marker pointing at that snapshot when the job list is equal to it and it is less than 24 hours old; otherwise a full snapshot. After a restart memory is empty, so the first one is always full.
- A 304 counts as "same as the last complete read": a marker while that is fresh. When a full one is due instead (first since a restart, or a day old), the poller makes the reader forget the board's ETag and reads it once more straight away, so a 200 brings the jobs. The same forgetting happens when a send to Kafka fails, so the next read isn't a 304 about a list that never arrived.
- An incomplete read sends a full snapshot with `complete: false` and is never what a marker points to.
- A failed read sends nothing and is logged. (Since PR 12 it is sent as a failed snapshot: see "A failed check is a third kind of snapshot".)
- A snapshot counts as sent only once Kafka acknowledges it, so a marker never points at a snapshot that didn't arrive.
- "Same content" compares the lists of job records directly; records compare by value, so no hash is needed.
- Boards are read one at a time, every 10 minutes counted from the end of the last round, plus up to a minute of random jitter. The first round also waits 10 minutes after start-up, so a poller restarting in a loop never reads a board more often. Only one poller runs.
- The snapshot carries the board's `companyId` from `ref.board`, so the detector doesn't need the database.

**Why.** The detector needs a full list at least daily and after restarts to trust its picture; in between, a marker saves sending the same few hundred jobs six times an hour.

**Rejected.** A SHA-256 of the serialised list (more code for the same answer, since the list is kept anyway); storing the last snapshot in the database (YAGNI: a full one after a restart is wanted anyway); resending the remembered list after a day of 304s (it would report a list nobody read that day); waiting a whole round after forgetting the ETag (the full snapshot would be 10 minutes late). The immediate second read goes through the same polite client, a second after the first, and happens at most about once a day per board.

## 2026-12-30: The producer is idempotent, waits for all replicas, and compresses with zstd

**Decision.** `KafkaTemplate` with Spring Boot's auto-configuration, set in `application.yaml`: `acks=all`, `enable.idempotence=true`, `compression-type=zstd`, `max.request.size` 8 MB. The value is the snapshot as JSON, written with Jackson like every other message; the key is the board id.

**Why.** Keying by board puts every snapshot of a board on one partition, in order, which the detector relies on. Idempotence stops a retried send from writing a duplicate; `acks=all` means a send only succeeds once it can't be lost by one broker failing. A board's JSON compresses well.

**Rejected.** A plain `KafkaProducer` (more wiring for nothing); Spring Kafka's JSON serializer (the events module's records already round-trip through a plain `JsonMapper`).

## 2026-12-30: The API reads with one SQL query, not through `persistence`

**Decision.** `GET /api/jobs` is one plain SQL query through Spring's `JdbcClient`: open jobs from `read.job` joined to `ref.company` for the name, newest first. The `api` module doesn't depend on `persistence` or JPA. It connects as `tacho_api`, which may only select from `read.job` and `ref.company`.

**Why.** The answer is a join shaped exactly like the contract, and the API never writes. A JPA entity for `read.job` plus a second for `ref.company` and a mapping between them would be more code to read the same columns. The role makes "the API only reads" a fact the database enforces, not a promise.

**Rejected.** Reusing `JobRow`: it has the company's id, not its name, and would bring JPA into a program that never writes. Paging: about 200 open jobs fit in one response; add it when they don't.

## 2026-12-30: The end-to-end test runs the programs in one JVM, with a fake board behind the readers' test seam

**Decision.** The end-to-end test lives in a test-only module, `e2e`. It starts Kafka (`apache/kafka:4.4.0`) and PostgreSQL (`postgres:18.7`) with Testcontainers, creates the topics with the same settings as compose's `topics` job, applies the real migrations, and starts poller, detector, projector and API in the same JVM, each as its own Spring application with its own settings. The poller's Greenhouse reader is swapped for one pointed at a local fake board, through the same test constructor PR 4's `PollerTest` uses. The poll interval is 2 seconds and the jitter 0. The test waits for the board's first job in `GET /api/jobs`, adds a second job to the board, and measures the milliseconds until the API lists it.

**Why.** The brief asked for a WireMock container on the Docker network, polled by the real containers. The readers' client only speaks https and refuses private addresses (the SSRF guard), so a container on a Docker network can't be polled without weakening that guard or adding a "test mode" setting to production, and a guard with an off switch is not a guard. The test seam already exists and is already trusted by `PollerTest`. Everything after the reader is exactly what runs in production: the same Spring applications, Kafka topics, migrations, roles and SQL.

**The gate.** The test measures the pipeline: from the board answering with the new job to `GET /api/jobs` listing it, about 0.2 seconds on the laptop. In normal running a new job waits at most one 10-minute interval plus up to 1 minute of jitter for its board to be read, plus that pipeline time: about 11 minutes, inside the 15-minute promise. Around a manual restart it can reach about 21 minutes, because the first round after start-up waits one interval on purpose, so a restart can never read a board more often than the data rules allow. So the gate holds in normal running, not across a restart. That is accepted: restarts are rare and done by hand, and compose has no restart policy, so a crash loop can't make them frequent.

**What it doesn't cover.** The container images and `compose.yaml` wiring (environment names, start order); `docker compose --profile app build` is checked by hand, and the laptop run with the live boards covers the rest.

**Rejected.** A WireMock container with an "allow private addresses" flag (weakens production for a test); four Spring contexts sharing one `@SpringBootTest` (bean and port clashes; separate `SpringApplicationBuilder`s keep them apart).

## 2026-12-30: The runnable jars get an `exec` classifier

**Decision.** `spring-boot-maven-plugin` writes each program's runnable jar as `<module>-<version>-exec.jar` and leaves the plain jar as the module's artifact.

**Why.** The `e2e` module depends on the four programs. By default the plugin replaces the plain jar with the runnable one, whose classes sit under `BOOT-INF/classes`, where no other module can load them.

## 2026-12-30: One Dockerfile for the four programs, built inside Docker

**Decision.** A single `Dockerfile` with a build argument `APP` builds any of the four programs. A first stage (`eclipse-temurin:21.0.13_9-jdk-noble`) runs `./mvnw -pl $APP -am package -DskipTests` with a cache mount for the Maven repository; the image itself is `eclipse-temurin:21.0.13_9-jre-noble` with only the jar, run as a non-root user. `compose.yaml` adds the programs under a profile `app`, so `docker compose up` still runs only the infrastructure. Each starts after `migrate` and `topics` have finished, connects as its own database role, and reaches Kafka at `kafka:19092`. The API listens on 0.0.0.0 inside its container and is published on 127.0.0.1:8080 only.

**Why.** The four programs are built the same way and differ only in the module name, so one recipe is enough. Building inside Docker means a fresh clone needs only Docker. The JRE image has no compiler or build tools, and a non-root user limits what a bug can do.

**Rejected.** One Dockerfile per program (four copies of the same lines); copying a jar built on the laptop (works only after a local build, and the image depends on what happened to be in `target/`); a container for the web app (`npm run dev` already serves it, with a proxy to the API); health checks for the programs (no program waits on another: each waits only on the migrations and topics being done, which in turn wait on PostgreSQL's and Kafka's health checks). There is no restart policy either: a program that stops, like the projector on a version gap, should stay stopped and be looked at.

## 2026-12-30: The end-to-end test runs on every pull request, nightly and on demand

**Decision.** `.github/workflows/e2e.yml` runs the e2e test on pull requests, nightly at 03:00 UTC and by hand. The `e2e` module is only in the Maven reactor with `-Pe2e`, so the regular `build` job doesn't run it.

**Why.** The plan was nightly only, because a whole-system test is usually slow. Measured, the whole Maven run takes well under a minute on the laptop (the test itself a few seconds after the containers start), far under the three minutes that would make it a burden on every pull request, and a break is caught before merging instead of the next morning. It stays a separate workflow so its failures read as "the system", not "a unit".

## 2026-12-30: `job.changed` carries before and after as plain values, one map entry per changed fact

**Decision.** `changes` maps a fact name, spelled as in `job.facts`, to `{before, after, source}`. `before` and `after` are any JSON value in the fact's own shape (a string for `title`, a list for `locations`), and `null` means the job didn't have the fact. In Java they are `Object` (String, List, Map, Number, Boolean or null), not Jackson's `JsonNode`. `source` is `feed` or `read`, open like `workMode`. The map is never empty, and the record keeps it sorted by fact name.

**Why.** Only what changed keeps the event small and makes "what changed?" the event itself, not a diff every reader has to work out; the cost is that a reader needs the job's earlier events to know its full facts, which `read.job` already keeps. `domain` will build these events and may not see Jackson, so the values must be plain Java. The price is that a record can't tell a missing `before` from `before: null`: both read as null. That is accepted on purpose: the schema still requires both keys, and the detector, the only writer, always writes them. The top-level `changes` map is sorted by fact name, so the facts are always written in the same order; values inside a fact are written as they come.

**Rejected.** Typed fields per fact (`titleBefore`, `titleAfter`, …): a schema change for every new fact the parser learns. `JsonNode` values: a Jackson type in `domain`, which the ArchUnit rule forbids.

## 2026-12-30: `job.closed` has no snapshot when a board is retired, and closed and reopened read open values as unknown

**Decision.** `snapshotId` is optional on `job.closed`: a close confirmed by a fetch names that snapshot; a close because the board was retired has none, and `detectedAt` and `firstMissingAt` are then the time it was retired. `reason` is an open string (`vanished`, `board_retired`) read into `CloseReason`, with `UNKNOWN` for anything newer, like `WorkMode`. The schemas also state the version floors the lifecycle implies: `job.changed` and `job.closed` at least 2, `job.reopened` at least 3.

**Why.** Retiring a board is something Hugo does by hand, not something a fetch saw, so inventing a snapshot id would make the field lie. An open reason lets a later close reason arrive without a new schema version; a reader that doesn't know it still shows the job as closed.

**Rejected.** A required `snapshotId` with a made-up value for retirements; a closed Java enum that fails on a new reason.

## 2026-12-30: Board events are a sealed `BoardEvent`; `board.status` may lack a good check

**Decision.** `board.unreachable`, `board.recovered` and `board.retired` are records nested in a sealed `BoardEvent`, with only `eventId`, `boardId`, `at` and, for unreachable, `since`. Each has its own schema file, like the job events. Their `eventId` is a content hash like the job events'. `board.status` (the compacted topic's value) has no `type` or `schema` field, like `board.state`, and both of its times are optional: `unreachableSince` is absent while the board answers, and `lastGoodCheckAt` is absent for a new board that has never answered.

**Why.** Board events go to their own topic and are keyed by board, so they share nothing with `JobEvent` beyond being events. Each board event is a few lines, so nesting them keeps the family in one file, as `BoardSnapshot` does. A compacted topic carries one kind of value, so a `type` would say nothing. A board added to the watchlist can fail from its very first check; a required `lastGoodCheckAt` would force a fake one, and making a required field optional later would break readers that relied on it.

**Rejected.** A `companyId` on board events: nothing reads it yet, and adding an optional field later is safe.

## 2026-12-30: The projector keeps a timeline beside the current picture, and a closed job's date is when Tacho knew

**Decision.** Every event the projector applies, `job.posted` and `job.discovered` included, is appended to `read.job_event` (job id, version, type, detected at, a short English summary), in the same transaction as `read.job` and the offset. The table is keyed by job id and version and only ever inserted into, with a plain insert, so a duplicate fails rather than overwrites. `job.changed` updates only the facts `read.job` keeps (title, link, locations, work mode); the others, like the description's fingerprint, reach only the timeline. `job.closed` sets `status` closed and `closed_at` to the event's `detectedAt`. `job.reopened` sets the job open again, clears `closed_at` and takes all its facts; without a site date the job keeps the source date and posted date it had. A `job.changed` for a closed job stops the projector: only open jobs change, so it is a bug upstream. Summaries are written by the projector: "posted", "discovered", "title changed", "locations and title changed" (facts in name order), "description updated" when only the description changed, "closed: vanished", "reopened". `GET /api/jobs/{jobId}` reads the job and its timeline in one repeatable-read transaction, returns any job Tacho has seen, open or closed, and answers 404 for any other id. The list stays open jobs only.

**Why.** One stream, two read models: the current picture answers "what is open now?", the timeline answers "what happened to this job?", and both are rebuilt from `job.events` alone. Writing the summary once, when the event is applied, keeps the API a plain select and the wording in one place. `detectedAt` because every other timeline entry is "when Tacho knew", and it is the only close time that exists for every reason: the job really closed sometime between `lastSeenAt` and `firstMissingAt`, which the event still carries if a screen ever wants the range. The job's id contains ':'; Spring decodes the path segment before matching, so `%3A` and a raw ':' both reach the same handler, and the contract test checks both.

**Rejected.** `closed_at = firstMissingAt`: precise-looking, but still only a bound, and it would differ from the moment the timeline shows the close. Building the summary in the API from stored `changes`: the API would need the event's JSON and the wording rules, and the projector already has both. A JPA entity for the API: see "The API reads with one SQL query".

## 2026-12-30: The board state keeps each job's last facts and version; `job.changed` compares them

**Decision.** `board.state` gains an optional `jobs` map: job id to `{version, facts}`, the version of the job's latest event and its facts as of that event. When a known job's facts in a new snapshot differ from those, the detector writes `job.changed` with only the differing facts (`before`, `after`, `source: feed`), at the next version, and stores the new facts. Facts are compared field by field; `locations` as a set, so a re-ordered list (or a repeated place) is not a change. A description-only change is an ordinary `job.changed` whose only key is `descriptionFingerprint`. Incomplete snapshots can change jobs. A job in `jobIds` without an entry in `jobs` (a state written before this change) takes the facts of the next snapshot that lists it as its baseline, at version 1, and that comparison gives no event. The change's event id hashes the job id, the type, the snapshot id and each change in fact-name order; the version is left out, as the domain doc says. Ids of posted and discovered events are hashed exactly as before.

**Why.** The detector can only say what changed if it remembers what was there, and that memory has to live in the same state store as the job ids, so events and state are saved in one transaction. Facts, not raw text: about 400 bytes a job, under 200 KB for the largest board on the watchlist (VML, 435 jobs), well under the changelog's 8 MB limit. An optional field means states already in the changelog still load; treating their jobs as "no baseline yet" costs at most one missed change per job, once, instead of a wave of false changes. Feeds don't promise an order for locations, so comparing lists in order would turn a re-sort into history. The stored facts stay in the order of the last event, so a re-order alone doesn't touch the state.

**Rejected.** Replacing `jobIds` with the map: `jobIds` is required in version 1 of the schema, and making it optional would break readers that rely on it. Keeping `status`, `lastSeenAt` or missing counts now: PR 11 and 12 need them and add them as optional fields of the same entry when their rules arrive. Storing the latest facts on every snapshot, re-ordered locations included: it changes the state without any event to explain it.

## 2026-12-30: A rebuild replays into the `rebuild` schema with the same projection, and stops at the end it saw

**Decision.** `java -jar projector.jar rebuild` empties `rebuild.job`, `rebuild.job_event` and `rebuild.consumer_offset`, replays `job.events` from offset 0 into them, and stops once every partition reaches the end offsets taken when it started (the last committed ones, with `read_committed`). It uses the same `Projection` and entities as the live projector: the entities name no schema, their native queries say `{h-schema}`, and the program sets Hibernate's `default_schema` to `read`, or to `rebuild` for a rebuild. Then it compares the two schemas with SQL `EXCEPT` both ways on all three tables, every column, logs the row counts, and throws (exit code 1) listing each row found on only one side. The `rebuild` tables come from migration V6, as `like read.* including all`; the projector role may read, write and truncate them. The rebuild never replaces the live tables.

**Why.** The milestone's gate is "a rebuild from events matches the live tables", and that is only proven if the rebuild runs the very code the live projector runs; a second copy of the projection could agree with itself and still be wrong. The rebuild's empty `consumer_offset` makes the existing "start at the saved position" start at 0 with no new code. Stopping at the end it saw lets the rebuild finish while the detector keeps writing. `consumer_offset` is compared too, so a difference can't come from the two copies having read different stretches of the log: stop the detector, the only writer of `job.events`, and let the live projector catch up before rebuilding. Nothing is ignored in the compare: every column of `read.job` and `read.job_event` is derived from the events alone. Swapping the rebuild into live is left out because the gate doesn't need it: a matching rebuild is, by definition, the same as what is already live.

**Rejected.** A schema name in a setting read by each query: every query would need it, and `{h-schema}` already does that. Hibernate's `default_schema` from an `application.properties` in the projector: in the end-to-end test all four programs share one classpath, and only one `application.properties` would be read. A `search_path` set on the connection: correct, but a less visible place for the one thing a rebuild changes. Creating the rebuild tables at run time: only Flyway changes tables. Swapping the rebuild into `read`: add it when a projection bug needs fixing in place.

## 2026-12-30: Jobs close after an hour of complete checks, unchanged markers count, and the 30% guard waits for a stable list

**Decision.**
- Each job in `board.state` gains `status` (`open` or `closed`), `lastSeenAt` and `firstMissingAt`, all optional so older states load: a missing status reads as open. The board gains `companyId`, `lastCompleteSnapshotId` and `heldSince`. Every time comes from a snapshot's `takenAt`, never a clock.
- Any snapshot that lists a job sees it: `lastSeenAt` moves to that snapshot and `firstMissingAt` is cleared. A complete check without an open job sets `firstMissingAt` (if not already set). The job closes, `reason: vanished`, at the first complete check at least an hour after `firstMissingAt`. Two complete checks in a row are implied: the one that set `firstMissingAt` and the one an hour later. There is no separate counter.
- Incomplete snapshots never close and never count as a miss, but a job they list is seen, which starts its clock over.
- **Unchanged markers count as complete checks.** The brief said they don't; the domain doc wins. The poller only sends a marker for a complete read equal to the last complete snapshot, and sends markers for most checks of a quiet board, so if markers didn't count a vanished job would close at the next full snapshot, up to a day later, not "an hour after it first went missing". A marker counts only when its `sameAs` is the state's `lastCompleteSnapshotId`; anything else gives nothing. It repeats that list at the marker's time: jobs already missing miss again, every other open job is seen. A close confirmed by a marker names the marker as its snapshot and takes the company from the state, since markers carry none.
- A closed job that is listed again, in any snapshot, gives `job.reopened` with all its facts at the next version, and is open and seen again. No `job.changed` goes with it. Silencing a reopen within 24 hours is the alerts consumer's job, not the detector's.
- **The 30% guard.** At a complete check, if at least 5 open jobs and more than 30% of the open jobs are missing, nothing closes. The guard holds from that check (`heldSince`) as long as the same set of jobs is missing at each complete check; when the set changes, it starts again. Once it has held for an hour, it lets go and the jobs close by the usual rule, which by then they all meet. Jobs posted meanwhile don't restart it: the list that must stay the same is the list of what vanished. An empty but valid feed is held and accepted the same way. Missing jobs still get `firstMissingAt` while held, since it is true.
- A job with no `lastSeenAt` (a state written before this change) or no entry at all (before facts were kept) is never closed and isn't counted by the guard until it is seen again, because its close couldn't say when it was last there.
- `job.closed`'s id hashes job id, type, snapshot id, reason, `lastSeenAt` and `firstMissingAt`; `job.reopened`'s is built like `job.posted`'s. Versions are left out, as for every event.

**Why.** Each guard turns a kind of broken check into "no news" instead of a closure: an error sends nothing, an incomplete list can't tell absence, and a feed that suddenly loses a third of its jobs is more likely broken than hiring-frozen. An hour of complete checks covers the hiccups seen on real boards while still closing on the same morning.

**Known ceilings.** Jobs from states written before this change have no `lastSeenAt`, so they don't close until they are seen again; accepted, because the only such states are the laptop's, from today. Each unchanged marker now rewrites the board state, because `lastSeenAt` moves: about 200 KB per check for VML, the largest board; accepted, since the changelog is compacted and keeps only the latest state per board. A marker that follows an incomplete check treats jobs seen only by that incomplete check as seen again, so they close at the next full snapshot instead (at most a day late, never early). The domain doc's outage picture shows a close ten minutes after the board recovers; the rule it states, and this code, close an hour after the first complete check without the job, dated between the last sighting before the outage and that check.

**Rejected.** A miss counter per job (the hour already implies it); ignoring unchanged markers (closes a day late); comparing whole job lists for the guard (every new posting on a busy board would restart it); storing the last complete list in the state to read markers exactly (hundreds of ids per board for an edge case that only makes a close late).

## 2026-12-30: A failed check is a third kind of snapshot; three in a row make a board unreachable; gaps are measured from the last good check

**Decision.**
- **No new topic.** The brief named a `board.check` message; the design's topic list has none, so a failed read goes on `board.snapshots` as a third kind of snapshot, `{snapshotId, boardId, takenAt, reason}`, told apart by `reason` the way `jobs` and `sameAs` tell the other two apart. The schema change is additive: a new `oneOf` branch, so every message already on the topic still validates. It is not forward compatible: a detector older than this sends a failed snapshot to the dead-letter topic, so the detector is deployed with or before the poller. The reader's reason travels as is, for a person reading the topic; a reader that gives none (an exception without a message) sends "no reason given", so the failure still counts.
- **Counting.** `board.state` gains `failedChecks` (missing means 0), `failingSince` (the first failed check of the run) and `lastGoodCheckAt`. A failed check only counts: it never touches a job, and it doesn't move `lastGoodCheckAt`. The third failure in a row writes `board.unreachable`, with `at` that check's time and `since` the first failure's. Further failures write nothing. The next check that got any answer from the board, full, incomplete or an unchanged marker (even one pointing at another snapshot), writes `board.recovered` and resets the count. Incomplete counts as an answer because the board was reachable; it still can't close jobs. Ids hash board, type, snapshot and, for unreachable, `since`.
- **board.status** is written after every check, changed or not, keyed by board: `lastGoodCheckAt` and, while unreachable, `unreachableSince`. It is not written for dead-lettered snapshots. Writing every time is simpler than comparing with the last status, and the topic is compacted, so only the newest per board is kept. All of it (state, job events, board events, status) goes out in the detector's one exactly-once transaction.
- **Gaps.** `board.state` also keeps `lastCompleteCheckAt`: the newest complete full snapshot, or an unchanged marker repeating one. When a full snapshot comes more than 24 hours after it, a job id never seen before is `job.discovered` if it has no site date, and `job.posted` if it has one. The gap is measured from the last *complete* check, as the brief says, not from `lastGoodCheckAt` (changed after review): an incomplete answer after an outage may have left jobs out, so it must not end the gap. `lastGoodCheckAt` still feeds `board.status`. The rule is kept exactly as the design words it: only jobs with no site date are discovered. A new job with a site date is posted whatever that date is, even one from before the gap began; comparing dates would add a rule the design doesn't have. Jobs missing after a gap need nothing new: the first complete check after it sets `firstMissingAt`, the last check before it is `lastSeenAt`, and they close under the usual rules, an hour later.
- `firstCheck` now accepts a failed snapshot: a board can fail from its very first check, and its status then has no `lastGoodCheckAt`.
- **Not in this PR: retiring a board.** `board.retired` closes jobs with `board_retired`, but it is an action Hugo takes by hand, and nothing in Tacho can retire a board yet (no screen, no command). The design doesn't need it for outages or gaps, so it waits for the PR that adds the action.

**Why.** The poller only reports; the detector decides, so the rule "3 failures" lives next to every other board rule. A snapshot kind instead of a topic keeps each board's checks in one ordered stream, which the count needs: on a second topic, a failure and the success after it could be read in either order.

**Known ceilings.** States written before this have no `lastCompleteCheckAt`, so the first full snapshot after the upgrade can't see a gap and posts any new job; after that check it is known. The design picture's outage case shows the close ten minutes after recovery; the rule, as noted for PR 11, closes an hour after the first complete check without the job.

**Rejected.** A `board.check` topic (not in the design, and it would lose the order with snapshots); counting failures in the poller (it would decide); comparing with the previous status before writing it (more code for a topic that keeps only the latest anyway); a `failed` boolean on full snapshots (a failed check has no job list, so a full snapshot without jobs would be a wrong state the type allows).

## 2026-12-30: A hand-written service worker caches only the app shell

**Decision.** The web app gets a manifest, three PNG icons drawn from an SVG `T` (192, 512 and a full-bleed maskable 512), and `web/public/sw.js`, written by hand. The worker caches the shell: `index.html`, the `/assets/` files it names (read from the page, since build names change every build), the manifest and icons. Navigation is network first, falling back to the cached page; every successful navigation refreshes the cache and drops the previous build's files. `/api` is never cached or even intercepted. A `push` shows `{title, body, url}` as a notification; tapping it focuses Tacho and goes to `url`, which is forced to Tacho's own origin. Only a successful `text/html` answer can become the cached shell, and a refresh adds the new build before dropping the old. A push whose payload isn't readable still shows a bare "Tacho". The worker is a module worker so its pure rules (`sw-rules.js`) are imported by it and by vitest alike, with no build step. `main.tsx` registers it only in production builds. `npm run serve` (build, then `vite preview`) serves it on 127.0.0.1:5173 with `strictPort` and the same `/api` proxy as the dev server, so the phone's `adb reverse tcp:5173` keeps working; the phone installs from `localhost`, a secure origin.

**Why.** Android only delivers Web Push to an installed web app with a service worker. Caching only the shell keeps the list always fresh, and lets the app open, with a clear failure to load, when the laptop is off. Registering in development would let a cached shell hide the code being edited.

**Rejected.** Workbox or `vite-plugin-pwa`: a dependency and a build plugin for about 40 lines. Precaching through a build-time asset list: needs a plugin; reading the page does the same at run time. Caching job data: the list must never be stale. Cache-first navigation: a new build would only show on the second open.

## 2026-12-30: The profile is one row in `me`, saved with an optimistic version; matching runs when jobs are read

**Decision.** `me.profile` holds one row (a `boolean` key that must be true): the filters (title keywords, excluded keywords, work modes, places), muted companies, quiet hours and merge window, and a `version`. `PUT /api/profile` saves with `update … where version = ?` and answers 409 when no row was updated. `tacho_api` may select and update that table and nothing else in `me`; it still only selects from `read` and `ref`. `GET /api/jobs?match=true` runs every open job through `Matching.match` in `domain`.

Matching compares whole words, ignoring case, accents and punctuation (`+` and `#` count as letters, for C++ and C#). An empty filter lets everything through, and each list holds at most 100 non-blank items. A job matches places if any of its places names one, remote jobs included. The place "Remote" matches only a location that is just "Remote"; the seed also lists "EU" and "Europe". A job that names no place, or whose work mode is unknown, is never hidden for that. Excluded keywords hide; muted companies still show (they only stop alerts, in PR 18).

**Remote narrows the design.** The domain doc lets a farther job match when it is "fully remote". Read literally on the live feed, that let 11 "Brazil (Remote)" jobs into 29 matches. A remote role listed for another country usually requires living there, so a remote job must still name one of the places; "Portugal (Remote)" matches, "Brazil (Remote)" doesn't. When the commute circle arrives, "fully remote" means remote from a place Hugo can live in.

**Why.** One row and one version is the smallest thing that stops two screens from overwriting each other's edits without telling. Matching at read time means a saved setting re-sorts every job at once, and events stay a description of the market. Whole words keep "java" from catching "JavaScript".

**Waiting.** Only the columns milestone 3 uses are built. From the schema design, `years`, `stack_known`, `stack_learning`, `languages`, `seniority`, `contracts` and `min_salary` wait for the description parser; home town, centre and `radius_km` wait for geocoding; alert switches and `digest_time` wait for their alerts; `me.profile_history` waits for "N more jobs now match" (milestone 4); `last_visit_at` comes with the Today screen (PR 17), its first reader and writer.

**Rejected.** Matching in SQL: a second copy of the rule. Storing a match per job: stale the moment a setting changes. A `profile_id` column for several profiles: there is one user.

## 2026-12-30: Today reads events after a cursor the client hands back; muting goes through the profile

**Decision.**
- V8 adds `read.job_event.recorded_at` (when the projector wrote the row, `clock_timestamp()`, also on the `rebuild` twin) and `me.profile.last_visit_at`, null until the first visit. Only `POST /api/today/seen` writes `last_visit_at`, and it does not bump the profile's `version`: marking Today seen must not make an open Settings form's save fail with a 409.
- `GET /api/today` returns `posted`, `changed`, `closed` and `reopened` events (never `discovered`) of jobs that match the profile now, recorded after `last_visit_at`, newest detected first, at most 100, with `since` (the cursor used) and `until` (the newest `recorded_at` of any job's event when it was read, or `since` if none). The cursor and the events come from one repeatable-read snapshot.
- **Seen moves to the given `until`, not to now.** The web app posts the `until` it was given once the list is on screen. An event written between the GET and the POST is newer than that, so it shows next time. The update never moves the cursor back (another tab may have seen more) and never past the newest event Tacho has, so a wrong client clock can't hide what comes later.
- `GET /api/companies` lists `ref.company` by name with open and matching job counts and `muted`. Muting saves the whole profile with `PUT /api/profile`, so it gets the same version check as Settings. On a 409 either screen reloads and says nothing was saved.
- The web app keeps its address-picks-the-view approach: `#/today`, `#/companies` and `#/settings` beside `#/` and `#/jobs/<id>`, with a bottom bar of four links. The Settings form is uncontrolled and keyed by the profile's version, so a save or a reload starts it over from what is stored. Lists are one item per line, since places such as "Viana do Castelo" contain spaces. The app opens on Today, the design's first screen; the job list moves to `#/`.
- **The cursor is when a row was recorded, not when its event was detected.** `detected_at` is the poll time, and one board's events reach the projector out of order across partitions, so a cursor on it would skip a row written after the GET but detected before. The projector writes in one thread, so a row written later is stamped later. `recorded_at` says nothing the events say, so the rebuild comparison leaves that one column out.
- Coming back to Today from a job shows the list already loaded (kept in memory for the life of the page) instead of an empty one; a page reload fetches afresh.

**Why.** "Since a cursor" is the plainest feed query there is, and handing the cursor back is what lets a feed skip nothing that arrives while it is being read. One writer and one version for every profile setting keeps two screens from overwriting each other.

**Known ceilings.** A table reset (a rebuild swapped in, or the read tables dropped and replayed) restamps every row, so Today may show one capped batch of old news again once. A second projector thread would need a commit-ordered sequence instead. When more than 100 matching events wait, the older ones are marked seen with the rest. A muted company's switch reflects the profile, so muting an id that leaves `ref.company` leaves it in the list harmlessly.

**Rejected.** Moving the cursor to the server's now (skips events written meanwhile); a cursor on `detected_at` (skips late rows, found in review); bumping the version on seen (spurious 409s in Settings); a separate mute endpoint (a second writer of the same column); a router library; the design's chart of open jobs over time, which waits for more than a few days of history.

## 2026-12-30: The alerts program waits for the projector, keeps its own positions in `me`, and starts at the newest event

**Decision.** A new `alerts` program reads every partition of `job.events` with a plain `KafkaConsumer` (`assign`, `read_committed`, no auto commit), as the projector does. Its positions live in `me.alert_offset`, saved in the same transaction as the alerts it holds. Before handling an event at offset *o* of partition *p*, it waits until `read.consumer_offset` for *p* is past *o*: both read the same partitions, so the offsets compare directly, and the job's facts in `read.job` then include that event. With no saved positions (first start, or a reset by deleting the rows) it seeks to the end of those partitions and saves the positions at once. `seekToEnd` is never called with an empty list: Kafka reads that as every partition, which would make each restart skip what arrived while it was down (the restart test caught this).

A matching `job.posted`, a `job.changed` that isn't only `descriptionFingerprint`, or a `job.reopened` at least 24 hours after its close becomes a row in `me.alert_pending` with the matching reasons, the profile version and the job's title. `job.discovered` and `job.closed` never alert; a muted company never alerts, and neither does a job the projector has already closed by the time the event is handled (the alerts lagged behind). Matching is `Matching.match` from `domain`, on the job's current facts in `read.job`.

**The close time is looked up.** The schema design says `job.reopened` carries `lastClosedAt`; it doesn't (`schemas/job.reopened.v1.json`). The event before a reopen is always its close, so the close time is the `detected_at` of `read.job_event` at version − 1, type `job.closed`. The projector has passed the reopen, so that row exists; if not, the program stops rather than guess. Adding `lastClosedAt` to the schema would need the detector to send it and old events would still lack it, so the lookup is needed anyway.

**Why.** Its own table, not `read.consumer_offset`: `read` is the projector's, emptied and refilled by a reset, and the rebuild compares `consumer_offset` row by row. Starting at the newest event means a reset never floods the phone. Waiting rather than reading facts from the event: `job.changed` carries only what changed, and one place (`read.job`) gives the whole job for every type. During a reset of `read` the projector starts from 0 again and the alerts simply pause.

**Known ceilings.** While the projector is behind on one partition, the whole consumer waits, the others included; at one user's volume that is a few seconds. Partitions are read once at start. After five minutes of waiting, and every five after, it logs a warning naming the partition and offset, since a stopped projector would otherwise silence every alert.

**Rejected.** A Kafka consumer group with committed offsets: the position would not be in the same transaction as the alerts. Reading the projector's progress from Kafka (its consumer has no group, so there is nothing to read). Spring Kafka, for the same reason as the projector.

## 2026-12-30: Alerts are recorded as sent before the push: at most once, never twice

**Decision.** Every 30 seconds the sender reads `me.alert_pending`. It sends nothing during quiet hours (Europe/Lisbon; a start equal to the end means none) or before the oldest held alert has waited the profile's merge window; the first alert opens the window and every alert that arrives in it rides along. When due, in one transaction it inserts the alerts into `me.alert_sent` (`on conflict (event_id) do nothing … returning event_id`) and deletes them from `alert_pending`. After the commit, one push goes to each subscription: one job says "New matching job" with its title and opens `/#/jobs/<id>`; several say "N new matching jobs" (counted by job), the newest one's title, and open `/`, which shows Today. An alert whose event id was already in `alert_sent` is dropped without a push.

**A crash between the commit and the push** loses that push: the alerts are recorded as sent, the phone hears nothing, and the jobs still show in Tacho. A 429 or 5xx is tried once more, two seconds later: the push service refused that push, so a retry can't deliver it twice. Any other error, a second 429 or 5xx, a timeout or an I/O error loses the push, and it is logged by the endpoint's host only. One phone's failure, an exception included, never stops the push to the others. Pushing first and recording after would turn the same crash into a second push of the same alerts, which is the one thing the design rules out. With no subscription at all, alerts are recorded without a push, so turning alerts on later doesn't deliver a backlog.

A 404 or 410 from the push service means the browser dropped the subscription: the sender deletes that row of `me.push_subscription`. That makes the alerts program a second writer of that table, beside the API; it only ever deletes, and only on the push service's word, so the brief's rule wins over "one writer per table" here. `tacho_alerts` may select and delete there, nothing more.

**The merge window, quiet hours and muted companies are read when sending**, not stored per alert (the schema design had a `due_at`): a change in Settings applies to alerts already held. A held alert keeps its `company_id` so that a company muted while its alert waits is dropped, without being recorded as sent. Failed pushes are logged with the push service's status, so a 403 (a subscription made with other VAPID keys) can be told from an outage.

**Only real push services.** `POST /api/push-subscription` takes only `https` endpoints at the browsers' push services (`fcm.googleapis.com`, `*.push.services.mozilla.com`, `*.notify.windows.com`, `*.push.apple.com`), since the alerts program posts to whatever is stored; anything else, including a port or user info, is a 400. `p256dh` must be a point on P-256, not just 65 bytes starting with 4. `DELETE /api/push-subscription`, with the endpoint in the body rather than the address, removes a row when the phone turns alerts off in Settings; it is idempotent. When the VAPID keys change, the web app finds the phone's subscription was made with the old key, unsubscribes it and offers the button again.

**Why.** Idempotent side effects need the record before the effect: the database can roll back, a push can't.

**Rejected.** Pushing inside the transaction (a crash after the push and before the commit pushes twice). Retrying after a timeout or an I/O error: the push may have arrived and only the answer been lost, so a retry could push twice. A `Topic` header to collapse undelivered pushes (it would drop the count of the earlier batch).

## 2026-12-30: Web Push with zerodep-web-push-java 2.1.5; VAPID keys in `.env`

**Decision.** `com.zerodeplibs:zerodep-web-push-java:2.1.5` (MIT) builds the request: the payload encrypted with aes128gcm (RFC 8291) and the VAPID `Authorization` header (RFC 8292), sent with the JDK's own `HttpClient`. The VAPID pair lives in `.env` as `VAPID_PUBLIC_KEY` (base64url of the uncompressed point, the form a browser's `applicationServerKey` takes) and `VAPID_PRIVATE_KEY` (base64url of the PKCS#8 DER key). `npm run vapid-keys` in `web/` prints a new pair with Node's `crypto`; nothing is committed. The web app reads only the public key, through Vite's `envDir: '..'` and an `envPrefix` that matches it alone. The VAPID subject is the project's GitHub page, not a person's address. Pushes have a TTL of a day and high urgency.

**Why.** Checked on Maven Central on 2026-12-30: zerodep's last release is December 2025, it has no runtime dependencies (the JDK's crypto and HTTP client), and supports Java 11+. `nl.martijndwars:web-push` 5.1.2 needs BouncyCastle 1.70 (`bcprov-jdk15on`, no longer updated), Apache's async client 4 and jose4j; `com.interaso:webpush` 1.3.0 (January 2026) is newer but written in Kotlin, so it brings the Kotlin standard library for a Java program; zerodep does the same job with nothing. Writing it with JDK crypto would be about 150 lines of ECDH, HKDF and AES-GCM to get exactly right, which a maintained library already tests. The integration test still decrypts a push the way a browser does, so a broken library would fail it.

**Rejected.** PEM files for the keys (multi-line values in `.env`, and the browser needs the raw public key anyway). A `GET` endpoint serving the public key (one more endpoint for a value that is fixed at build time).

**Not applied from review: `${VAPID_PUBLIC_KEY:?…}` in compose.** Compose checks required variables across the whole file, whatever services or profiles are run, so `docker compose up` for the infrastructure alone, and CI's migrations job (which copies `.env.example`), would fail without VAPID keys. The alerts program fails at start instead, with the command that makes the keys.

## 2026-12-30: The end-to-end test reaches a fake push service through a proxy, not a test-only allow-list

**Decision.** The e2e test runs the alerts program with the other four and saves the phone's subscription through `POST /api/push-subscription`, with a real-looking endpoint, `https://fcm.googleapis.com/fcm/send/e2e-phone`. The test JVM's default `ProxySelector` sends requests for that one host through a `MockWebServer` acting as an HTTPS proxy, which answers the tunnelled request itself with a certificate for `fcm.googleapis.com` made by the JDK's `keytool` and trusted through the default `SSLContext`. Both defaults are set before the alerts program builds its `HttpClient` and put back after. The test makes its own VAPID pair and the phone's P-256 key and auth secret, checks the VAPID signature, and decrypts the push as the phone would. The profile is saved through `PUT /api/profile` with one title keyword no other test's job has, a one-minute merge window and no quiet hours (start equal to end), so the result never depends on the hour the test runs.

**Why.** No production code changes: the API's allow-list (real push services only, https, no port) and the alerts program's HTTP client are the ones that ship. A setting that widened the allow-list for tests would be a way around a security check left in production code; inserting the subscription straight into the database would skip the API.

**Known ceilings.** The proxy and TLS defaults are JVM-wide, so they suit a test JVM only. Every fake board answers with the same jobs, so the test first waits until every Greenhouse board has had its first check; the matching job is then posted on each of them and the push says "N new matching jobs", which also shows the merge. The one-minute merge window, the smallest above none, makes the test about two minutes longer; the printed time from board change to push includes it.

**Rejected.** A test-only setting to accept other push hosts or ports (see Why). `okhttp-tls` for the certificate: one more dependency for what `keytool` already does.
