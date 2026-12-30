FROM eclipse-temurin:27-jre-alpine
LABEL maintainer="Paulo Gustavo Veiga <pveiga@wisemapping.com>"

# Build argument to optionally download New Relic
ARG ENABLE_NEWRELIC=false

# The eclipse-temurin base is rebuilt only every few weeks, so its Alpine packages
# (OpenSSL, busybox, zlib, expat...) lag behind security fixes.
RUN apk upgrade --no-cache

# Create non-root user for security
RUN addgroup -g 1001 -S wisemapping && \
    adduser -S -u 1001 -G wisemapping wisemapping

VOLUME /tmp
COPY --chown=wisemapping:wisemapping distribution/api/env-config.sh /app/config-gen.sh
COPY --chown=wisemapping:wisemapping wise-api/target/wisemapping-api.jar /app/wisemapping-api.jar
RUN chmod +x /app/config-gen.sh

# Create app directory and conditionally download New Relic agent
RUN mkdir -p /app && \
    if [ "$ENABLE_NEWRELIC" = "true" ]; then \
        apk add --no-cache curl && \
        curl -o /app/newrelic.jar https://download.newrelic.com/newrelic/java-agent/newrelic-agent/current/newrelic.jar && \
        chown wisemapping:wisemapping /app/newrelic.jar && \
        apk del curl; \
    fi

WORKDIR /app
USER wisemapping

# The heap takes half of the container's memory. The other half is for what lives outside
# it: the classes (Spring, Hibernate, the AWS SDK), the threads, the code cache and the
# New Relic agent. At 60%, a 1 GB container ran at 85-100% of its memory and restarted.
ENV JAVA_OPTS="-XX:InitialRAMPercentage=50 -XX:MaxRAMPercentage=50"

# -XX:-UseBASE64Intrinsics mitigates CVE-2026-114938 ("Java4Shell") on JDKs older
# than 27.0.1.1. Kept outside JAVA_OPTS so overriding JAVA_OPTS cannot drop it.
ENTRYPOINT ["sh", "-c", "/app/config-gen.sh && java -XX:-UseBASE64Intrinsics ${JAVA_OPTS} ${NEW_RELIC_OPTS} -Dspring.config.additional-location=optional:file:/app/config/ -jar wisemapping-api.jar"]