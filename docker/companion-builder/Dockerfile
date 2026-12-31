# Reproducible SovereignTV Flutter Companion builder (extends android-tv-builder)
ARG BASE_IMAGE=ghcr.io/milestones-media-group-llc/sovereigntv-android-tv-builder:latest
FROM ${BASE_IMAGE}

ARG FLUTTER_CHANNEL=stable

ENV FLUTTER_HOME=/opt/flutter \
    PUB_CACHE=/cache/pub \
    PATH=/opt/flutter/bin:/opt/flutter/bin/cache/dart-sdk/bin:${PATH}

RUN mkdir -p /cache/pub \
    && git clone --depth 1 --branch "${FLUTTER_CHANNEL}" https://github.com/flutter/flutter.git "${FLUTTER_HOME}" \
    && git config --global --add safe.directory "${FLUTTER_HOME}" \
    && flutter config --no-analytics \
    && flutter precache --android --no-ios --no-web --no-linux --no-macos --no-windows

WORKDIR /workspace
