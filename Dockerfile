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

FROM dhi.io/maven:3-jdk21-alpine3.23-dev AS build
WORKDIR /app
COPY pom.xml ./
RUN mvn -B dependency:go-offline
COPY src ./src
COPY --from=frontend /app/frontend/dist ./frontend/dist
RUN mvn -B -DskipTests package
RUN <<'EOF'
set -eu
cat > /tmp/HealthProbe.java <<'JAVA'
import java.net.HttpURLConnection;
import java.net.URI;

public class HealthProbe {
    public static void main(String[] args) throws Exception {
        var connection = (HttpURLConnection) URI.create("http://127.0.0.1:8080/api/health")
                .toURL().openConnection();
        connection.setConnectTimeout(1000);
        connection.setReadTimeout(1000);
        connection.setInstanceFollowRedirects(false);
        try {
            int status = connection.getResponseCode();
            if (status != 200) {
                throw new IllegalStateException("Health endpoint returned HTTP " + status);
            }
        } finally {
            connection.disconnect();
        }
    }
}
JAVA
javac -d /app /tmp/HealthProbe.java
EOF

FROM dhi.io/eclipse-temurin:21-alpine3.23 AS runtime
WORKDIR /app
COPY --from=build /app/target/bank-in-a-box-1.0-SNAPSHOT.jar /app/app.jar
COPY --from=build /app/src/main/resources/config.yml /app/config.yml
COPY --from=build /app/HealthProbe.class /app/HealthProbe.class
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=3s --start-period=30s --retries=3 \
    CMD ["java", "-cp", "/app", "HealthProbe"]
CMD ["java", "-jar", "/app/app.jar", "server", "/app/config.yml"]
