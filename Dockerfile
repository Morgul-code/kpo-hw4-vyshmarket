# syntax=docker/dockerfile:1
FROM eclipse-temurin:25-jdk-noble@sha256:0538ad255ad3893e3598b0b46f0314ae258481d483428c28f0ec3743602ac210 AS build

ARG APP_MODULE=orders-service
WORKDIR /workspace
COPY . .
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    chmod +x gradlew \
    && ./gradlew --no-daemon --console=plain ":${APP_MODULE}:bootJar" \
    && cp "${APP_MODULE}"/build/libs/*.jar application.jar

FROM eclipse-temurin:25-jre-noble@sha256:4d4dcd22a86e89648ddee73ca484ae307df38d26c33a7475fe0b0458d2da2c0e

ARG APP_PORT=8082
ENV SERVER_PORT=${APP_PORT}
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 app \
    && useradd --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app

WORKDIR /app
COPY --from=build /workspace/application.jar ./application.jar
USER 10001:10001
EXPOSE ${APP_PORT}
HEALTHCHECK --interval=10s --timeout=4s --start-period=25s --retries=6 \
    CMD curl --fail --silent --show-error --max-time 3 "http://127.0.0.1:${SERVER_PORT}/actuator/health" >/dev/null
ENTRYPOINT ["java", "-jar", "/app/application.jar"]
