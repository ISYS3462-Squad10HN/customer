FROM maven:3.9.11-eclipse-temurin-21 AS build

WORKDIR /src
COPY pom.xml .
COPY services/ services/
COPY infra/api-gateway/ infra/api-gateway/
COPY infra/discovery-server/ infra/discovery-server/
ARG MODULE_PATH
ARG ARTIFACT
RUN --mount=type=cache,id=roomscanner-maven,target=/root/.m2,sharing=locked \
    mvn --batch-mode --no-transfer-progress -pl "$MODULE_PATH" -am -Dmaven.test.skip=true package \
    && cp "$MODULE_PATH/target/$ARTIFACT.jar" /app.jar

FROM eclipse-temurin:21-jre-jammy

WORKDIR /app
COPY --from=build --chown=10001:10001 /app.jar ./app.jar
ENV SERVER_ADDRESS=0.0.0.0
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
