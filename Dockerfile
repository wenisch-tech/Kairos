# syntax=docker/dockerfile:1.29@sha256:572cebbc2b15e6f84c077742952674889cb63cd5e9b80abdffcbe587b6f19183

# CI passes the base image pinned to the digest it resolved, so the base.digest label is exact.
ARG BASE_IMAGE=cgr.dev/chainguard/jre:latest
FROM ${BASE_IMAGE}
WORKDIR /app

ARG BUILD_DATE
ARG BUILD_VERSION
ARG BUILD_REVISION
ARG BASE_DIGEST

# https://github.com/opencontainers/image-spec/blob/main/annotations.md
# Keep in step with the metadata list in .github/workflows/_docker.yml. Labels are public and
# unverified: no secrets, e-mail addresses or internal names. Origin is proven by the signature.
LABEL org.opencontainers.image.title="Kairos" \
      org.opencontainers.image.description="Self-hosted uptime and availability monitoring for HTTP, TCP and Docker resources, with outage history, notifications and status pages." \
      org.opencontainers.image.url="https://wenisch.tech/solutions/kairos/" \
      org.opencontainers.image.documentation="https://wenisch.tech/solutions/kairos/docs/quickstart/" \
      org.opencontainers.image.source="https://github.com/wenisch-tech/Kairos" \
      org.opencontainers.image.authors="Jean-Fabian Wenisch (https://wenisch.tech)" \
      org.opencontainers.image.vendor="wenisch.tech" \
      org.opencontainers.image.licenses="AGPL-3.0-only" \
      org.opencontainers.image.version="${BUILD_VERSION}" \
      org.opencontainers.image.revision="${BUILD_REVISION}" \
      org.opencontainers.image.created="${BUILD_DATE}" \
      org.opencontainers.image.base.name="cgr.dev/chainguard/jre:latest" \
      org.opencontainers.image.base.digest="${BASE_DIGEST}" \
      tech.wenisch.image.verify="https://wenisch.tech/solutions/kairos/docs/quickstart/#image-metadata-and-verification"

# Runtime-only image: Docker/OCI checks use registry HTTPS APIs.
# No Docker daemon, Docker CLI, or Podman tooling is included.
ENV DOCKER_HOST=unix:///dev/null
ENV CONTAINERS_CONF=/dev/null
ENV JAVA_TOOL_OPTIONS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=20.0 -XX:+UseG1GC -Djava.security.egd=file:/dev/urandom"

COPY target/kairos-*.jar /app/app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
