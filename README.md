# Tacho

A personal job radar: it watches public career-site feeds and tells me when a matching job appears.

Work in progress.

To build, point `JAVA_HOME` at a Java 21 JDK (for example `export JAVA_HOME=/opt/homebrew/opt/openjdk@21`) and run `./mvnw verify`.

## Running it

Copy `.env.example` to `.env` first; every command below reads it.

- `docker compose up` runs only the infrastructure: PostgreSQL, the migrations, Kafka and its topics.
- `docker compose --profile app up --build` runs the whole of milestone 1 on top: poller, detector, projector and the API on http://127.0.0.1:8080. The poller reads the real boards, ten minutes after it starts and every ten minutes after that. Run one stack only: two pollers would read every board twice as often.
- The web app runs outside Docker: `cd web && npm ci && npm run dev`, which proxies `/api` to the API (see `web/README.md`).

To run one program from the laptop instead, against `docker compose up`: `./mvnw -pl poller -am package -DskipTests && set -a && . ./.env && set +a && java -jar poller/target/poller-0.1.0-SNAPSHOT-exec.jar`.

## The end-to-end test

`./mvnw -Pe2e verify -pl e2e -am -Dtest=EndToEndTest -Dsurefire.failIfNoSpecifiedTests=false` starts Kafka and PostgreSQL in containers and all four programs in one JVM, adds a job to a fake Greenhouse board and prints how long it took to reach `GET /api/jobs`. It is left out of the plain `./mvnw verify`.
