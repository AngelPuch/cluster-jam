FROM eclipse-temurin:21-jdk-jammy@sha256:b2711c65970c1227197c29c46e669bfdbb137524e9da0e664703a140ec25a040 AS build

RUN apt-get update \
    && apt-get install -y --no-install-recommends unzip \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /workspace
COPY .mvn ./.mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B dependency:go-offline
COPY config ./config
COPY src ./src
RUN ./mvnw -B package -DskipTests \
    && cp target/catalog-service-*.jar /workspace/app.jar

FROM eclipse-temurin:21-jre-jammy@sha256:a8bff88f760e87e0c8844f8461f807c203fd5e8f78c951c843024647e965eaf5 AS runtime

ARG SERVICE_VERSION=0.1.0
ARG VCS_REF=local
LABEL org.opencontainers.image.title="Cluster JAM Catalog Service" \
    org.opencontainers.image.version="${SERVICE_VERSION}" \
    org.opencontainers.image.revision="${VCS_REF}" \
    org.opencontainers.image.source="https://github.com/AngelPuch/cluster-jam"

ENV APP_ENV=production \
    HTTP_ADDRESS=0.0.0.0 \
    HTTP_PORT=8083 \
    SERVICE_VERSION=${SERVICE_VERSION}

RUN if ! command -v curl >/dev/null 2>&1; then \
        apt-get update \
        && apt-get install -y --no-install-recommends curl \
        && rm -rf /var/lib/apt/lists/*; \
    fi \
    && groupadd --gid 10001 catalog \
    && useradd --uid 10001 --gid 10001 --no-create-home --shell /usr/sbin/nologin catalog

WORKDIR /app
COPY --from=build /workspace/app.jar ./app.jar
USER 10001:10001
EXPOSE 8083
HEALTHCHECK --interval=10s --timeout=3s --start-period=25s --retries=3 \
    CMD ["curl", "-fsS", "--max-time", "2", "http://127.0.0.1:8083/health/live"]
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
