# syntax=docker/dockerfile:1

# One image with the backend and the web UI inside. Build it from the repository root:
#
#   docker build -t postfly .
#
# A release gives its version, which Postfly shows, and is built for two platforms:
#
#   docker buildx build --build-arg VERSION=0.1.0 --platform linux/amd64,linux/arm64 .
#
# The first two stages make the same files on every platform, Java classes and a static web UI,
# so they run once, on the platform of the machine that builds ($BUILDPLATFORM). Only the last
# stage is made for each platform, and it only copies them.

# 1. Build the web UI, a static export in apps/web/out.
FROM --platform=$BUILDPLATFORM node:26-slim AS web
WORKDIR /repo
ENV CI=true NEXT_TELEMETRY_DISABLED=1 TURBO_TELEMETRY_DISABLED=1

# Node no longer ships corepack, so install the pnpm version that package.json pins.
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
RUN npm install --global "$(node -p "require('./package.json').packageManager")"

# Download dependencies from the lockfile alone, so this layer survives source changes.
RUN --mount=type=cache,id=pnpm-store,target=/pnpm/store \
    pnpm config set store-dir /pnpm/store && pnpm fetch

COPY .npmrc turbo.json tsconfig.json ./
COPY apps/ apps/
COPY packages/ packages/
RUN --mount=type=cache,id=pnpm-store,target=/pnpm/store \
    pnpm install --frozen-lockfile --offline \
    && pnpm exec turbo run build --filter=web

# 2. Build the backend jar with the web UI inside it.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS backend
WORKDIR /repo/backend

# The version of a release, such as 0.1.0. Without it, the jar has the version of the pom.
ARG VERSION

COPY backend/mvnw ./
COPY backend/.mvn/ .mvn/
COPY backend/pom.xml ./
COPY backend/src/ src/
COPY --from=web /repo/apps/web/out/ src/main/resources/static/

# Tests are skipped here: they need Docker for their database and run in CI instead.
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw --batch-mode --no-transfer-progress -DskipTests ${VERSION:+-Drevision=$VERSION} package

# Split the jar into layers, so a code change does not re-ship every dependency.
RUN cp target/postfly-*.jar postfly.jar \
    && java -Djarmode=tools -jar postfly.jar extract --layers --destination extracted

# 3. Runtime: a slim JRE and a non-root user.
FROM eclipse-temurin:25-jre-alpine
RUN addgroup -S -g 10001 postfly && adduser -S -u 10001 -G postfly postfly

# The data folder: what Postfly keeps outside the database, which is its encryption key unless
# POSTFLY_ENCRYPTION_KEY is set. A volume that is mounted here for the first time gets the
# owner and the mode of this folder.
#
# There is no VOLUME instruction on purpose. It would give every container that mounts nothing
# a volume without a name, and the key in it would be as good as lost. Without one, a container
# that is started again on its database with no key says so and does not start.
RUN mkdir /data && chown postfly:postfly /data && chmod 700 /data
ENV POSTFLY_DATA_DIR=/data

WORKDIR /app

COPY --from=backend /repo/backend/extracted/dependencies/ ./
COPY --from=backend /repo/backend/extracted/spring-boot-loader/ ./
COPY --from=backend /repo/backend/extracted/snapshot-dependencies/ ./
COPY --from=backend /repo/backend/extracted/application/ ./

USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "postfly.jar"]
