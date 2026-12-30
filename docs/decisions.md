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

**Decision.** The detector's state per board (`board.state.v1`) is the sorted list of every job id seen on it. A job that vanishes stays in the list.

**Why.** Milestone 1 only posts and discovers. Keeping vanished jobs means one that disappears for a check and comes back is not posted a second time; milestone 2 turns that case into `job.reopened` and adds what it needs for closing (last seen, facts) to the state then.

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

**Decision.** The Kafka Streams topology reads and writes raw bytes, and the processor turns them into records with Jackson inside a `try`. A snapshot that can't be read, or that the rule rejects, is forwarded unchanged to `dlq.board.snapshots` with the reason in a `tacho.error` header.

**Why.** One `try` around reading and deciding covers both kinds of bad snapshot, keeps the original bytes for the dead letter, and needs no custom serde or exception handler. Both sinks hang off the one processor, which picks one by name.

**Rejected.** A `DeserializationExceptionHandler`: it catches only unreadable bytes, not snapshots the rule rejects, and would need its own producer for the dead letter.
