# Secman Backend Container
# Expects the fat JAR to be pre-built on the host (build-all.sh handles this).
# This avoids needing 4GB+ RAM inside Docker for the Kotlin/Gradle compilation.
FROM eclipse-temurin:25-jre

LABEL maintainer="secman"
LABEL description="Secman backend (Micronaut/Kotlin)"

# curl for the HEALTHCHECK; the JRE image does not ship it.
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# Copy the pre-built fat JAR from the host
COPY docker/backend/app.jar app.jar

# Backend port
EXPOSE 8080

# Environment defaults for Docker networking (non-secret only — see below).
ENV DB_CONNECT=jdbc:mariadb://secman-db:3306/secman
ENV DB_USERNAME=secman
ENV SECMAN_AUTH_COOKIE_SECURE=false
ENV FRONTEND_URL=https://localhost:8443
ENV SECMAN_BACKEND_URL=https://localhost:8443

# Security-sensitive vars (DB_PASSWORD, JWT_SECRET, SECMAN_ENCRYPTION_PASSWORD,
# SECMAN_ENCRYPTION_SALT, ...) intentionally have NO baked default — a dev
# fallback here would eventually leak into a real deployment. Inject them at
# `docker run -e` / compose `env_file` time. See docker/README.md.

# A new database is completed on first boot (FreshInstallSchema), then Flyway migrates it on
# upgrades. Set FLYWAY_DATASOURCES_DEFAULT_ENABLED=false only for a database that an older
# image created, which has no Flyway history.
ENV SECMAN_FRESH_INSTALL_SCHEMA=true
ENV FLYWAY_DATASOURCES_DEFAULT_ENABLED=true
# The first admin password comes from SECMAN_BOOTSTRAP_ADMIN_PASSWORD, never from the logs.
ENV SECMAN_BOOTSTRAP_PRINT_PASSWORD=false

# JVM tuning for container.
#
# Percentage, not -Xmx: the explicit -Xmx512m this replaces overrode the cgroup limit, so
# raising the container's memory did nothing and the backend OOM'd on any full-table read
# (2026-07-30 import incident). 75% is safe here because — unlike docker/aws/Dockerfile —
# the JVM is the only process in this image.
#
# On OOM: dump, then exit, so the HEALTHCHECK/orchestrator restarts a clean JVM instead of
# leaving a poisoned one serving traffic. Mount /tmp to keep dumps.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=25.0 -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/tmp/secman-backend-oom.hprof -XX:+ExitOnOutOfMemoryError"

RUN groupadd --system --gid 10001 secman \
 && useradd --system --uid 10001 --gid secman --no-create-home secman \
 && mkdir -p /app/logs \
 && chown secman:secman /app/logs
USER 10001:10001

HEALTHCHECK --interval=10s --timeout=5s --retries=12 --start-period=60s \
  CMD curl -sf http://localhost:8080/health || exit 1

# `exec` so the JVM replaces the shell as PID 1: signals reach it directly and its exit
# code (notably from -XX:+ExitOnOutOfMemoryError) propagates to the orchestrator.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
