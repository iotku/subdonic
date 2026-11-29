# Build with the project's Gradle wrapper so the Gradle version matches local/CI builds.
# eclipse-temurin is multi-arch (amd64 + arm64); some gradle:* tags are amd64-only.
FROM eclipse-temurin:21-jdk-jammy AS builder
WORKDIR /app

# Resolve dependencies in their own layer so source-only changes rebuild faster
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew dependencies --no-daemon -q > /dev/null

COPY src src
RUN ./gradlew bootJar --no-daemon

# Run (We want -jammy so we know we have a good glibc version for libdave)
FROM eclipse-temurin:21-jre-jammy

WORKDIR /app

# Copy built JAR from builder stage
COPY --from=builder /app/build/libs/*.jar app.jar

# Springboot port
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
