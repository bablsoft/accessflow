# syntax=docker/dockerfile:1.7
# Build context is the repository root (see release.yml / docker-compose) so the connector
# catalog at ./connectors and the help documentation corpus at ./help-corpus can be bundled into
# the jar. Build with: docker build -f backend/Dockerfile .

FROM maven:3-eclipse-temurin-25-alpine AS build
WORKDIR /workspace
# Fail fast (minutes, not hours) when a remote repo is unreachable. Maven Resolver's request timeout
# defaults to 30 min, so an outage of an extra repo like build.shibboleth.net (which serves OpenSAML,
# not available on Maven Central) would otherwise hang the cold dependency resolution indefinitely.
# These bounds are generous for normal artifact downloads and only bite when a repo is actually down.
# A timeout is never retried. The retry count is for refused requests: on HTTP 429 or 503 Maven waits
# 5, 10, 15, 20, then 25 s, so a rate limit that lasts fails the build after about 75 s.
# The names must be aether.transport.http.*: Maven 3.10 silently ignores the older aether.connector.*.
ENV MAVEN_RESOLVER_TIMEOUTS="-Daether.transport.http.connectTimeout=15000 -Daether.transport.http.requestTimeout=60000 -Daether.transport.http.retryHandler.count=5"
COPY backend/pom.xml ./
# go-offline alone is not enough: it shuffles the POM's dependencies on every run, and Maven breaks
# same-depth version ties by their order, so it can cache other versions than `package` needs.
# dependency:resolve uses the build's own resolution and adds whatever go-offline got wrong.
RUN mvn -B -q $MAVEN_RESOLVER_TIMEOUTS -DskipTests -Dmaven.test.skip=true \
        dependency:go-offline dependency:resolve
COPY backend/src src
COPY connectors /workspace/connectors
COPY help-corpus /workspace/help-corpus
# Spotless and Checkstyle are bound to the `validate` phase, so they would otherwise run on every
# image build — including the three e2e stacks, the Terraform acceptance stack and the Actions
# smoke test. This is a packaging step for code CI has already gated in the `backend` job, and
# checkstyle.xml is not part of this build context, so skip both here.
# Offline (-o) on purpose: everything must come from the layer above, so a refused or slow Maven
# Central request cannot fail a build whose dependency layer is cached.
RUN mvn -B -o -DskipTests -Dmaven.test.skip=true \
        -Dcheckstyle.skip=true -Dspotless.check.skip=true \
        -Dconnectors.dir=/workspace/connectors \
        -Dhelp.corpus.dir=/workspace/help-corpus package && \
    mv target/*-exec.jar target/app.jar

FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app
COPY --from=build --chown=app:app /workspace/target/app.jar /app/app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
