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
