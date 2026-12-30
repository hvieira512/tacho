# Tacho

A personal job radar: it watches public career-site feeds and tells me when a matching job appears.

Work in progress.

To build, point `JAVA_HOME` at a Java 21 JDK (for example `export JAVA_HOME=/opt/homebrew/opt/openjdk@21`) and run `./mvnw verify`.

To run PostgreSQL and Kafka locally, copy `.env.example` to `.env`, then run `docker compose up`. To start the poller against them: `./mvnw -pl poller -am package -DskipTests && set -a && . ./.env && set +a && java -jar poller/target/poller-0.1.0-SNAPSHOT.jar` (it reads the real boards). Run one poller only: each one reads every board, so two would read them twice as often.
