# One image recipe for every Java program; APP picks which: poller, detector, projector, api or alerts.
# docker compose --profile app build builds all five.

FROM eclipse-temurin:21.0.13_9-jdk-noble AS build
ARG APP
WORKDIR /src
COPY . .
# The cache mount keeps downloaded dependencies between builds, so only the first one is slow.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -pl ${APP} -am package -DskipTests \
    && cp ${APP}/target/${APP}-*-exec.jar /app.jar

# Only a JRE at run time: smaller, and no compiler inside the running container.
FROM eclipse-temurin:21.0.13_9-jre-noble
RUN useradd --system --no-create-home tacho
USER tacho
COPY --from=build /app.jar /app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
