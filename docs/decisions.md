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

## 2026-12-30: The API reads with one SQL query, not through `persistence`

**Decision.** `GET /api/jobs` is one plain SQL query through Spring's `JdbcClient`: open jobs from `read.job` joined to `ref.company` for the name, newest first. The `api` module doesn't depend on `persistence` or JPA. It connects as `tacho_api`, which may only select from `read.job` and `ref.company`.

**Why.** The answer is a join shaped exactly like the contract, and the API never writes. A JPA entity for `read.job` plus a second for `ref.company` and a mapping between them would be more code to read the same columns. The role makes "the API only reads" a fact the database enforces, not a promise.

**Rejected.** Reusing `JobRow`: it has the company's id, not its name, and would bring JPA into a program that never writes. Paging: about 200 open jobs fit in one response; add it when they don't.
