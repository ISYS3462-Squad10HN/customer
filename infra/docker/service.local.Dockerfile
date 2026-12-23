FROM maven:3.10.2-eclipse-temurin-27@sha256:f290c21ed5f807f94c4d9cb4bfd7d73fa2be3b3905ee508130352935eea0e23f AS build

WORKDIR /src
COPY pom.xml .
COPY services/ services/
COPY infra/api-gateway/ infra/api-gateway/
COPY infra/service-registry/ infra/service-registry/
ARG MODULE_PATH
ARG ARTIFACT
RUN --mount=type=cache,id=roomscanner-maven,target=/root/.m2,sharing=locked \
    mvn --batch-mode --no-transfer-progress -pl "$MODULE_PATH" -am -Dmaven.test.skip=true package \
    && cp "$MODULE_PATH/target/$ARTIFACT.jar" /app.jar

FROM eclipse-temurin:25-jre-jammy@sha256:61902da0fe68cdaaf5f17c467b2caefad3fe5c82c8de7bc5a994b6d3cb32c9d0

WORKDIR /app
COPY --from=build --chown=10001:10001 /app.jar ./app.jar
ENV SERVER_ADDRESS=0.0.0.0
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
