# Working on Tacho

Read this before writing or reviewing code here. It applies to every contributor, human or agent.

## How a change gets in

1. **One pull request, one idea.** A PR builds only what its brief asks for. Each PR gets its own branch and git worktree. Never commit to `main` directly.
2. **Brief first.** Before code, the PR's brief says what is built, why, and which decisions it makes. Decisions not in the brief get raised, not quietly taken.
3. **Build with tests.** `./mvnw verify` passes locally with Java 21 before anything is reviewed.
4. **Code review before the PR is opened.** Every change is reviewed by someone who didn't write it, reading the diff cold, without the author's reasoning. The review uses the checklist below. Every finding is fixed or answered in writing before the PR goes up.
5. **The PR description** says what changed and ends with a short **What to learn here** section: the ideas a reader should take away.
6. **A human approves before merge.** CI must be green: build, tests and the secret scan.

## Review checklist

- **Correct:** does it do what the brief says, including the edge cases (empty feed, error page, time zones, restarts)?
- **Tested:** is there a test that fails if the behaviour breaks? Does a bug fix come with the test that reproduces it?
- **Necessary:** could anything be deleted and nothing lost? Unused code, speculative options and "for later" scaffolding go.
- **Clear:** do the names say what things are? Could someone new follow it without asking?
- **In its layer:** does each module stay inside its dependency rules (below)?
- **Safe:** no secrets, input from feeds treated as untrusted, the data rules kept.

## Principles

Use these as judgement, not ritual. When two pull in different directions, the order below decides.

- **YAGNI: you aren't gonna need it.** Build for today's requirement. No interface with one implementation, no factory for one product, no setting for a value that never changes. Add it when the second case actually arrives.
- **KISS: keep it simple.** Prefer the boring, obvious solution. Standard library and the frameworks already in use come before new dependencies.
- **DRY: don't repeat yourself, about knowledge.** One rule (when a job closes, what counts as a match) lives in one place. Two pieces of code that merely look alike are not duplication. Wait for the third copy before abstracting: a little duplication is cheaper than the wrong abstraction.
- **SOLID, where it pays:**
  - *Single responsibility:* a class has one reason to change. A reader reads, a detector detects, a projector projects.
  - *Open/closed:* new hiring systems arrive as new `FeedReader` implementations, without editing the poller.
  - *Liskov substitution:* every implementation of an interface honours its contract. A reader that can't parse a feed reports an incomplete check; it never returns an empty list as if the board were empty.
  - *Interface segregation:* small interfaces shaped by their callers.
  - *Dependency inversion:* `domain` defines what it needs. Kafka, PostgreSQL and HTTP are adapters at the edges. An interface is earned by a real boundary or a second implementation, never added "just in case".
- **Composition over inheritance.** Inheritance only for true "is a" relationships, and rarely.
- **Make wrong states impossible.** Records and immutable values; sealed types for events; no `null` inside `domain`; `Optional` only as a return type.
- **Fail fast and loudly.** Validate at the boundaries (feeds, HTTP requests, messages). Never swallow an exception; never skip a message silently.
- **Time is injected.** Use a `Clock`, never `Instant.now()` directly. Instants in UTC; dates and quiet hours in Europe/Lisbon.
- **Comments say why, not what.** If code needs a comment to explain what it does, rename or simplify it first.

## Modules and their rules

- `events` depends only on Jackson, which reads and writes its records as JSON. `domain` depends only on `events` and the JDK.
- Frameworks (Spring, Kafka, JPA) stay out of `domain`. An ArchUnit test enforces this for `domain`, and Jackson is the only main-scope dependency in `events`' `pom.xml`; a red ArchUnit test is a design conversation, not an obstacle to work around.
- Beyond `events` and `domain`, which form the skeleton, a module is created by the PR that first puts real code in it.

## Tests

- Test behaviour through public methods, not private details.
- `domain` tests are plain, fast unit tests: no Spring, no containers.
- Integration tests use Testcontainers with the real Kafka and PostgreSQL.
- Recorded feed responses are trimmed to their structure: descriptions replaced with filler, no names or email addresses.

## Data rules

- Read only public job feeds and sitemaps, at most once per board every 10 minutes, and respect robots.txt. One exception: when a board answers 304 but a full snapshot is due, the poller reads it once more straight away without the ETag, at most about once a day per board (see `docs/decisions.md`).
- Identify honestly as Tacho. Never imitate a browser or work around a block.
- Store facts and link to the original posting. Never republish job descriptions.
- Never read LinkedIn, Indeed or Glassdoor.

## Commits

- Short, imperative subject that says why, e.g. "Close jobs only after two complete checks".
- The author is the person responsible for the change. No co-author or "generated by" trailers.
- No secrets, ever. `.env` files are ignored; configuration comes from the environment.
