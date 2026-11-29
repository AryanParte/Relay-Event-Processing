# Pinned multi-architecture image indexes; see deploy/README.md for provenance.
FROM node:24.22.3-alpine3.24@sha256:116b800c3754b440ee0aa3ed2f20f5bf3d99a554bfd9adeea09ea8017f6e85f5 AS dashboard-build
WORKDIR /workspace/dashboard
COPY dashboard/package.json dashboard/package-lock.json ./
RUN npm ci
COPY dashboard/ ./
RUN npm run build

FROM maven:3.9.12-eclipse-temurin-21-alpine@sha256:8b2f036477a5bc9fbeb16cfb7301c484d7fff727b1c4907301ac665526bd7a8e AS java-build
WORKDIR /workspace
COPY pom.xml ./
COPY relay-adapter-api/ relay-adapter-api/
COPY relay-app/ relay-app/
COPY demo-services/ demo-services/
COPY docs/api/ docs/api/
COPY examples/adapter-example/ examples/adapter-example/
COPY --from=dashboard-build /workspace/dashboard/dist/ relay-app/src/main/resources/static/
RUN mvn --batch-mode --no-transfer-progress -DskipTests package

FROM eclipse-temurin:21.0.13.1_2-jre-alpine-3.24@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime-base
RUN addgroup -S relay && adduser -S -G relay relay
WORKDIR /app
USER relay
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --start-period=40s --retries=6 \
    CMD wget -q -O /dev/null http://127.0.0.1:8080/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

FROM runtime-base AS relay
COPY --from=java-build --chown=relay:relay /workspace/relay-app/target/relay-app-0.1.0-SNAPSHOT.jar /app/app.jar

FROM runtime-base AS demo-service
COPY --from=java-build --chown=relay:relay /workspace/demo-services/target/demo-services-0.1.0-SNAPSHOT.jar /app/app.jar
