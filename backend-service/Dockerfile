# Build from the REPO ROOT so Maven sees the parent pom:
#   docker build -f backend-service/Dockerfile -t backend-service .
# (docker compose does this for you.)

# ---- Stage 1: build the jar with Maven + JDK 21 ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
# The cache mount keeps downloaded dependencies between builds, so rebuilds are fast.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -q -pl backend-service -am package -DskipTests

# ---- Stage 2: small runtime image with only a JRE ----
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 app
COPY --from=build /src/backend-service/target/backend-service.jar app.jar
USER app
EXPOSE 8080
# Size the heap from the container's memory limit, not the host's.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
