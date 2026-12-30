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
- A failed read sends nothing and is logged.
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
