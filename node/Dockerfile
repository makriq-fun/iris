# syntax=docker/dockerfile:1

FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /src

COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY protocol ./protocol
COPY node ./node

RUN chmod +x ./gradlew \
    && ./gradlew :node:installDist -PskipApp=true --no-daemon

FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache ffmpeg tzdata tini curl

WORKDIR /opt/iris-node
COPY --from=builder /src/node/build/install/iris-node /opt/iris-node

ENV IRIS_CONFIG=/config/config.json \
    IRIS_DATA_DIR=/data

VOLUME ["/config", "/data"]
EXPOSE 8443

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8443/health >/dev/null || curl -fsSk https://127.0.0.1:8443/health >/dev/null || exit 1

ENTRYPOINT ["/sbin/tini", "--", "/opt/iris-node/bin/iris-node"]
CMD ["serve", "--config", "/config/config.json"]
