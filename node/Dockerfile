# syntax=docker/dockerfile:1

FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /src

COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY protocol ./protocol
COPY node ./node

RUN chmod +x ./gradlew \
    && ./gradlew :node:installDist -PskipApp=true --no-daemon

# Build pinned NCNN (CPU-only, SIMPLEOMP) + iris-detector natively for TARGETARCH.
FROM eclipse-temurin:21-jre-alpine AS detector-builder
ARG NCNN_VERSION=20261020
ARG NCNN_SHA256=968d8d8e65ccadc803322f8238736176e0f9c929fcf484895f58a63e6b227127

RUN apk add --no-cache \
    build-base \
    cmake \
    ninja \
    curl \
    tar \
    linux-headers

WORKDIR /build
RUN curl -fsSL "https://codeload.github.com/Tencent/ncnn/tar.gz/refs/tags/${NCNN_VERSION}" -o ncnn.tar.gz \
    && echo "${NCNN_SHA256}  ncnn.tar.gz" | sha256sum -c - \
    && tar -xzf ncnn.tar.gz \
    && rm ncnn.tar.gz \
    && cmake -S "ncnn-${NCNN_VERSION}" -B ncnn-build -G Ninja \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_INSTALL_PREFIX=/opt/ncnn \
        -DNCNN_SHARED_LIB=OFF \
        -DNCNN_VULKAN=OFF \
        -DNCNN_OPENMP=OFF \
        -DNCNN_SIMPLEOMP=ON \
        -DNCNN_RUNTIME_CPU=ON \
        -DNCNN_PIXEL=ON \
        -DNCNN_PIXEL_ROTATE=OFF \
        -DNCNN_PIXEL_AFFINE=OFF \
        -DNCNN_PIXEL_DRAWING=OFF \
        -DNCNN_BUILD_TOOLS=OFF \
        -DNCNN_BUILD_EXAMPLES=OFF \
        -DNCNN_BUILD_BENCHMARK=OFF \
        -DNCNN_BUILD_TESTS=OFF \
        -DNCNN_PYTHON=OFF \
        -DNCNN_C_API=OFF \
        -DNCNN_DISABLE_RTTI=OFF \
    && cmake --build ncnn-build --target install \
    && rm -rf "ncnn-${NCNN_VERSION}" ncnn-build

COPY node/detector /build/detector
RUN cmake -S /build/detector -B /build/detector-build -G Ninja \
        -DCMAKE_BUILD_TYPE=Release \
        -Dncnn_DIR=/opt/ncnn/lib/cmake/ncnn \
    && cmake --build /build/detector-build \
    && strip /build/detector-build/iris-detector \
    && install -d /opt/out/bin /opt/out/models \
    && install -m 0755 /build/detector-build/iris-detector /opt/out/bin/iris-detector

# Optional default model weights (Ultralytics YOLOv8n NCNN export, AGPL-3.0).
# Pass --build-arg DETECTOR_BUNDLE_MODEL=false to omit bundled weights.
FROM alpine:3.21 AS model-fetcher
ARG DETECTOR_BUNDLE_MODEL=true
ARG MODEL_COMMIT=45681cf121a3b12caab69c94f8b0ca336024e054
ARG MODEL_PARAM_SHA256=bb2f26ccdb0981f4e8aed01b531079d3924b877e17ec1bfcfc45e9b7fb4f8d1a
ARG MODEL_BIN_SHA256=c7c01d61a7b9b9fe5c5e5300dcc6413777de93083fe4765a2af190d94bc15dcf

RUN apk add --no-cache curl \
    && mkdir -p /models \
    && if [ "$DETECTOR_BUNDLE_MODEL" = "true" ]; then \
        curl -fsSL "https://raw.githubusercontent.com/nihui/ncnn-assets/${MODEL_COMMIT}/models/yolov8n.ncnn.param" -o /models/yolov8n.ncnn.param \
        && curl -fsSL "https://raw.githubusercontent.com/nihui/ncnn-assets/${MODEL_COMMIT}/models/yolov8n.ncnn.bin" -o /models/yolov8n.ncnn.bin \
        && echo "${MODEL_PARAM_SHA256}  /models/yolov8n.ncnn.param" | sha256sum -c - \
        && echo "${MODEL_BIN_SHA256}  /models/yolov8n.ncnn.bin" | sha256sum -c - ; \
    fi

FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache ffmpeg tzdata tini curl libstdc++ libgcc util-linux-misc

WORKDIR /opt/iris-node
COPY --from=builder /src/node/build/install/iris-node /opt/iris-node
COPY --from=detector-builder /opt/out/bin/iris-detector /opt/iris-node/bin/iris-detector
COPY --from=model-fetcher /models /opt/iris-node/models

RUN if [ -f /opt/iris-node/models/yolov8n.ncnn.param ]; then \
        /opt/iris-node/bin/iris-detector \
            --param /opt/iris-node/models/yolov8n.ncnn.param \
            --bin /opt/iris-node/models/yolov8n.ncnn.bin \
            --width 640 --height 384 \
            --frame-width 640 --frame-height 360 \
            --threads 1 --self-test ; \
    fi

ENV IRIS_CONFIG=/config/config.json \
    IRIS_DATA_DIR=/data

VOLUME ["/config", "/data"]
EXPOSE 8443

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8443/health >/dev/null || curl -fsSk https://127.0.0.1:8443/health >/dev/null || exit 1

ENTRYPOINT ["/sbin/tini", "--", "/opt/iris-node/bin/iris-node"]
CMD ["serve", "--config", "/config/config.json"]
