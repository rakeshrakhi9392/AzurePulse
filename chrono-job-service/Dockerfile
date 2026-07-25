# Production image for chrono-job-service
#
# Build from the repository root (multi-module Maven context required):
#   docker build -f chrono-job-service/Dockerfile -t chrono-job-service:local .
#
# Runtime Java: 17 (matches parent POM java.version — not README's Java 21 claim)
# Port: 8081 (service + K8s containerPort / probes)

# ---------- build ----------
FROM eclipse-temurin:17-jdk-jammy AS build

WORKDIR /workspace

# Install Maven in the build stage (no Maven wrapper in this repo)
ARG MAVEN_VERSION=3.9.6
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl ca-certificates \
    && curl -fsSL "https://archive.apache.org/dist/maven/maven-3/${MAVEN_VERSION}/binaries/apache-maven-${MAVEN_VERSION}-bin.tar.gz" \
         | tar -xz -C /opt \
    && ln -s "/opt/apache-maven-${MAVEN_VERSION}/bin/mvn" /usr/local/bin/mvn \
    && rm -rf /var/lib/apt/lists/*

# Copy the full reactor so parent modules resolve (chrono-bom, chrono-common, …).
# .dockerignore keeps the context lean (excludes target/, .git/, docs, etc.).
COPY pom.xml .
COPY chrono-bom chrono-bom
COPY chrono-common chrono-common
COPY chrono-job-service chrono-job-service
COPY chrono-auth-service/pom.xml chrono-auth-service/pom.xml
COPY chrono-scheduler-service/pom.xml chrono-scheduler-service/pom.xml
COPY chrono-executor-service/pom.xml chrono-executor-service/pom.xml
COPY chrono-api-gateway/pom.xml chrono-api-gateway/pom.xml

# Build job-service and its reactor dependencies only (-am pulls chrono-bom + chrono-common)
RUN mvn -B -pl chrono-job-service -am -DskipTests package \
    && JAR="$(ls chrono-job-service/target/chrono-job-service-*.jar | grep -v '\.original$' | head -n 1)" \
    && cp "$JAR" /workspace/app.jar

# ---------- runtime ----------
FROM eclipse-temurin:17-jre-jammy AS runtime

# Match Helm/K8s securityContext runAsUser/runAsGroup 10001
RUN groupadd --system --gid 10001 chronoflow \
    && useradd --system --uid 10001 --gid chronoflow --home-dir /app --shell /usr/sbin/nologin chronoflow \
    && mkdir -p /app \
    && chown -R chronoflow:chronoflow /app

WORKDIR /app

COPY --from=build --chown=chronoflow:chronoflow /workspace/app.jar /app/app.jar

USER 10001:10001

EXPOSE 8081

ENV SERVER_PORT=8081 \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0"

# K8s probes use /actuator/health (see k8s/base/job-service.yaml)
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
