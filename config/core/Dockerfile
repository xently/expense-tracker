# syntax=docker/dockerfile:1
FROM eclipse-temurin:25-jdk-jammy AS builder

RUN apt-get update && \
    apt-get install -y --no-install-recommends curl unzip && \
    rm -rf /var/lib/apt/lists/*

WORKDIR /workspace

COPY kotlin kotlin.bat project.yaml libs.versions.toml ./
COPY core ./core
COPY server ./server
COPY app ./app

RUN --mount=type=cache,target=/root/.cache/JetBrains/Kotlin \
    ./kotlin package -m server -f executable-jar -v release

FROM eclipse-temurin:25-jre-jammy

ARG OTEL_AGENT_VERSION=2.34.0

RUN apt-get update && \
    apt-get install -y --no-install-recommends curl && \
    rm -rf /var/lib/apt/lists/*

ENV PORT=8080 \
    JAVA_OPTS="-XX:InitialRAMPercentage=25 -XX:MaxRAMPercentage=75"

RUN groupadd -g 1000 app && \
    useradd -u 1000 -g app -m -s /bin/bash app

WORKDIR /app

RUN curl -fsSL "https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v${OTEL_AGENT_VERSION}/opentelemetry-javaagent.jar" \
        -o /app/opentelemetry-javaagent.jar && \
    mkdir -p /app/logs && \
    chown -R app:app /app

COPY --from=builder --chown=app:app /workspace/build/tasks/_server_executableJarJvm/server-jvm-executable.jar /app/server.jar

VOLUME ["/app/logs"]

USER app

EXPOSE 8080

CMD ["sh", "-c", "exec java ${OTEL_EXPORTER_OTLP_ENDPOINT:+-javaagent:/app/opentelemetry-javaagent.jar} ${JAVA_OPTS:-} -jar /app/server.jar"]
