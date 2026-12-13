# syntax=docker/dockerfile:1
FROM eclipse-temurin:25-jdk-jammy AS builder

RUN apt-get update && \
    apt-get install -y --no-install-recommends curl unzip libatomic1 && \
    rm -rf /var/lib/apt/lists/*

WORKDIR /workspace

COPY kotlin kotlin.bat project.yaml libs.versions.toml ./
COPY core ./core
COPY app ./app
COPY server/module.yaml ./server/module.yaml

RUN --mount=type=cache,target=/root/.cache/JetBrains/Kotlin \
    ./kotlin build -m webApp -p wasmJs -v release

FROM nginx:1.31-alpine

RUN grep -qE '(^|[[:space:]])mjs([[:space:]]|;)' /etc/nginx/mime.types || \
    sed -i 's|application/javascript[[:space:]]\+js;|application/javascript js mjs;|' /etc/nginx/mime.types

COPY config/web/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=builder /workspace/build/tasks/_webApp_buildWasmJsAppWasmJsRelease /usr/share/nginx/html

EXPOSE 80
