# Tacho

A personal job radar: it watches public career-site feeds and tells me when a matching job appears.

Work in progress.

To build, point `JAVA_HOME` at a Java 21 JDK (for example `export JAVA_HOME=/opt/homebrew/opt/openjdk@21`) and run `./mvnw verify`.

To run the database locally, copy `.env.example` to `.env`, then run `docker compose up`.
