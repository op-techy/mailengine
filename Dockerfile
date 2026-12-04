# syntax=docker/dockerfile:1

# Stage 1: Build with Java 21
# JDK image is multi-arch (amd64 + arm64); the Gradle wrapper below downloads the build's own Gradle version
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app

COPY gradlew .
COPY gradle gradle
COPY build.gradle .
COPY settings.gradle .

# Gradle and every dependency are downloaded in their own layer, before the source is copied in, so the layer
# is rebuilt only when the build files change. Local builds and CI's layer cache (cache-to: type=gha) reuse it,
# so a code change downloads nothing (no Maven Central rate limits). This build stage is not in the final image.
RUN ./gradlew --no-daemon downloadDependencies

COPY src src

# --offline: everything needed was downloaded above
RUN ./gradlew --no-daemon --offline clean build -x test

# Stage 2: Runtime with Java 21 JRE
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
# Run as an unprivileged user, not root
RUN addgroup -S app && adduser -S app -G app
COPY --from=build --chown=app:app /app/build/libs/*.jar app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
