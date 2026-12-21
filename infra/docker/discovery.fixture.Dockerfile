FROM maven:3.10.0-eclipse-temurin-25 AS build
WORKDIR /src
COPY pom.xml .
COPY services/discovery-service/ services/discovery-service/
COPY apps/web/src/features/discovery/fixtures/*.tsv apps/web/src/features/discovery/fixtures/
RUN --mount=type=cache,id=roomscanner-maven,target=/root/.m2,sharing=locked \
    mvn -B -ntp -f services/discovery-service/pom.xml test-compile dependency:copy-dependencies -DincludeScope=test -DoutputDirectory=/libs

FROM eclipse-temurin:25-jre-jammy
WORKDIR /app
COPY --from=build /libs ./libs
COPY --from=build /src/services/discovery-service/target/classes ./classes
COPY --from=build /src/services/discovery-service/target/test-classes ./fixtures
# Restrictive source archives can leave copied resources readable only by root.
RUN chmod -R a+rX /app/classes /app/fixtures
USER 10001:10001
RUN test -r /app/classes/application.yml && test -r /app/fixtures/markets.tsv && test -r /app/fixtures/branches.tsv
ENTRYPOINT ["java","-cp","fixtures:classes:libs/*","io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication","--server.address=0.0.0.0"]
