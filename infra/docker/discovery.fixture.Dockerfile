FROM maven:3.10.2-eclipse-temurin-25@sha256:25a72c8162e96dc6ed3a4e73abc5487bdf23860a57a0b5917f63ba6b8ff8eea2 AS build
WORKDIR /src
COPY pom.xml .
COPY services/registry-client-security/ services/registry-client-security/
COPY services/discovery-service/ services/discovery-service/
COPY apps/web/src/features/discovery/fixtures/*.tsv apps/web/src/features/discovery/fixtures/
RUN --mount=type=cache,id=roomscanner-maven,target=/root/.m2,sharing=locked \
    mvn -B -ntp -N -f pom.xml -Dmaven.test.skip=true install \
    && mvn -B -ntp -f services/registry-client-security/pom.xml -Dmaven.test.skip=true install \
    && mvn -B -ntp -f services/discovery-service/pom.xml test-compile dependency:copy-dependencies -DincludeScope=test -DoutputDirectory=/libs

# Only the isolated Testing build compiles the provider against the existing test catalogue.
FROM build AS provider-build
COPY infra/testing-cd/provider/*.java services/discovery-service/src/test/java/io/roomscanner/customer/discovery/fixtures/
RUN --mount=type=cache,id=roomscanner-maven,target=/root/.m2,sharing=locked \
    mvn -B -ntp -f services/discovery-service/pom.xml test \
      -Dtest='Fixture*Test,TestingProviderTest'

FROM eclipse-temurin:25-jre-jammy@sha256:61902da0fe68cdaaf5f17c467b2caefad3fe5c82c8de7bc5a994b6d3cb32c9d0 AS runtime
WORKDIR /app
COPY --from=build /libs ./libs
COPY --from=build /src/services/discovery-service/target/classes ./classes
COPY --from=build /src/services/discovery-service/target/test-classes ./fixtures
# Restrictive source archives can leave copied resources readable only by root.
RUN chmod -R a+rX /app/classes /app/fixtures
USER 10001:10001
RUN test -r /app/classes/application.yml && test -r /app/fixtures/markets.tsv && test -r /app/fixtures/branches.tsv
ENTRYPOINT ["java","-cp","fixtures:classes:libs/*","io.roomscanner.customer.discovery.fixtures.FixtureDiscoveryApplication","--server.address=0.0.0.0"]

# VM6 uses the local profile (DB/Redis readiness and Eureka). Keep that real
# infrastructure; replace only the provider catalogue, not service readiness.
FROM runtime AS testing
ENV DISCOVERY_CATALOGUE_TESTING_MARKETS=true
COPY --from=provider-build --chown=10001:10001 /src/services/discovery-service/target/test-classes ./fixtures
LABEL io.roomscanner.testing.provider="1"
LABEL io.roomscanner.fixture=true
CMD ["--spring.autoconfigure.exclude="]

# Keep the existing no-database demo as the default build.
FROM runtime AS demo
