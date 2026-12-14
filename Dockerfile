# syntax=docker/dockerfile:1

# The image of the application. Every instance runs it; LEDGERLY_ROLES says whether one serves the API (api), does
# the background work (worker), or both (the default):
#
#   docker build -t ledgerly-app .
#   docker run -e LEDGERLY_ROLES=worker ledgerly-app
#
# compose.yaml builds it for its "full" profile.

# ---- build
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
# The cache mount keeps the Gradle distribution and the downloaded dependencies from one build to the next.
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew :ledger-app:bootJar --no-daemon -Dorg.gradle.jvmargs="-Xmx1g -Dfile.encoding=UTF-8"

# ---- extract: splits the jar into layers, so the dependencies (most of the bytes, rarely changed) and the
# application's own classes (few bytes, changed by every commit) end up in different image layers.
FROM eclipse-temurin:25-jre-alpine AS extract
WORKDIR /builder
COPY --from=build /src/ledger-app/build/libs/ libs/
# Next to the executable jar Gradle also builds a "-plain" jar without the dependencies. Take the executable one.
RUN mv "$(ls libs/*.jar | grep -v -- '-plain\.jar$')" application.jar \
    && java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# ---- run
FROM eclipse-temurin:25-jre-alpine
RUN adduser -S -u 1001 app
WORKDIR /application
COPY --from=extract /builder/extracted/dependencies/ ./
COPY --from=extract /builder/extracted/spring-boot-loader/ ./
COPY --from=extract /builder/extracted/snapshot-dependencies/ ./
COPY --from=extract /builder/extracted/application/ ./
# Training run for the AOT cache: start the application context, record the classes it loads and links, and exit.
# It runs here, in the final image, because the cache is only valid for the same JDK and the same class path.
# Nothing else is reachable while an image is built, so the aot-training profile turns off whatever would
# connect to the database or to Kafka during startup. The run has both roles, so the cache serves either.
RUN java -XX:AOTCacheOutput=app.aot -Dspring.context.exit=onRefresh -Dspring.profiles.active=aot-training \
        -jar application.jar \
    && rm -f app.aot.config
USER app
# The cache holds objects for the heap (about 6 MB), which the JVM copies into the old generation as it starts. In a
# small container it picks the serial collector with an initial heap of 1/64 of the memory, 8 MB in 512 MB, whose old
# generation is too small for them, and then it refuses to start at all. 64 MB leaves room for the cache to grow.
ENTRYPOINT ["java", "-XX:AOTCache=app.aot", "-Xms64m", "-jar", "application.jar"]
