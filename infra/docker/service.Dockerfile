FROM eclipse-temurin:25-jre-jammy@sha256:61902da0fe68cdaaf5f17c467b2caefad3fe5c82c8de7bc5a994b6d3cb32c9d0

ARG MODULE_PATH
ARG ARTIFACT
WORKDIR /app
COPY --chown=10001:10001 ${MODULE_PATH}/target/${ARTIFACT}.jar app.jar

ENV SERVER_ADDRESS=0.0.0.0
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
