FROM eclipse-temurin:25-jre-jammy

ARG MODULE_PATH
ARG ARTIFACT
WORKDIR /app
COPY --chown=10001:10001 ${MODULE_PATH}/target/${ARTIFACT}.jar app.jar

ENV SERVER_ADDRESS=0.0.0.0
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
