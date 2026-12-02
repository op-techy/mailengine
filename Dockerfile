# syntax=docker/dockerfile:1

# Stage 1: Build with Java 21
# JDK image is multi-arch (amd64 + arm64); the Gradle wrapper below downloads the build's own Gradle version
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app

COPY gradlew .
COPY gradle gradle
COPY build.gradle .
COPY settings.gradle .
COPY src src

# The Gradle home (wrapper distribution + downloaded dependencies) is kept in a BuildKit cache that survives
# between builds, so only the first build downloads everything. It is not part of the image.
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon clean build -x test

# Stage 2: Runtime with Java 21 JRE
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
# Run as an unprivileged user, not root
RUN addgroup -S app && adduser -S app -G app
COPY --from=build --chown=app:app /app/build/libs/*.jar app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
