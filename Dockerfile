# syntax=docker/dockerfile:1
FROM dhi.io/node:24-alpine-dev AS frontend
WORKDIR /app/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN --mount=type=secret,id=cfs_feed_token,required=true \
    --mount=type=tmpfs,target=/run/cfs-auth \
    set +x; set -eu; umask 077; \
    token="$(cat /run/secrets/cfs_feed_token)"; \
    test -n "$token"; \
    registry=https://pkgs.dev.azure.com/github-cfs/GitHubCFS/_packaging/github-cfs-oss/npm/registry/; \
    auth_path=//pkgs.dev.azure.com/github-cfs/GitHubCFS/_packaging/github-cfs-oss/npm; \
    printf 'registry=%s\nreplace-registry-host=npmjs\n%s/registry/:_authToken=%s\n%s/:_authToken=%s\n' \
      "$registry" "$auth_path" "$token" "$auth_path" "$token" > /run/cfs-auth/npmrc; \
    unset token; \
    : > /run/cfs-auth/global-npmrc; \
    export NPM_CONFIG_USERCONFIG=/run/cfs-auth/npmrc \
      NPM_CONFIG_GLOBALCONFIG=/run/cfs-auth/global-npmrc \
      NPM_CONFIG_CACHE=/run/cfs-auth/npm-cache \
      NPM_CONFIG_REGISTRY="$registry" \
      NPM_CONFIG_REPLACE_REGISTRY_HOST=npmjs \
      NPM_CONFIG_UPDATE_NOTIFIER=false; \
    npm ci
COPY frontend/ ./
RUN npm run build

FROM maven:3-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml ./
RUN mvn -B dependency:go-offline
COPY src ./src
COPY --from=frontend /app/frontend/dist ./frontend/dist
RUN mvn -B -DskipTests package
COPY docker/HealthCheck.java ./healthcheck/
RUN javac --release 21 -d ./healthcheck ./healthcheck/HealthCheck.java

# Docker Hardened Image: no shell or package manager, runs as nonroot (65532).
FROM dhi.io/eclipse-temurin:21-alpine3.23 AS runtime
WORKDIR /app
COPY --from=build --chown=65532:65532 /app/target/bank-in-a-box-1.0-SNAPSHOT.jar /app/app.jar
COPY --from=build --chown=65532:65532 /app/src/main/resources/config.yml /app/config.yml
COPY --from=build --chown=65532:65532 /app/healthcheck/HealthCheck.class /app/healthcheck/
USER 65532:65532
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=10s --start-period=30s --retries=3 \
    CMD ["java", "-cp", "/app/healthcheck", "HealthCheck", "http://127.0.0.1:8080/api/health"]
CMD ["java", "-jar", "/app/app.jar", "server", "/app/config.yml"]
