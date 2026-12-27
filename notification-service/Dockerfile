# The build stage is byte-identical in every service's Dockerfile, so a compose build runs it once and shares it
# (ADR-029). scripts/check-ci.sh fails if they differ. Only the runtime stage below is this service's own.
FROM maven:3.9.16-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml ./
COPY common-events ./common-events
COPY common-starter ./common-starter
COPY common-messaging ./common-messaging
COPY auth-service ./auth-service
COPY api-gateway ./api-gateway
COPY policy-service ./policy-service
COPY payment-service ./payment-service
COPY claim-service ./claim-service
COPY notification-service ./notification-service
# The reactor lists every module, so infra-tests must exist even though it is not built here.
COPY infra-tests ./infra-tests
RUN mvn -B -q -T 1C -pl '!infra-tests' package -DskipTests

FROM eclipse-temurin:21-jre
RUN groupadd --system --gid 10001 app && useradd --system --uid 10001 --gid app app
WORKDIR /app
COPY --from=build /workspace/notification-service/target/notification-service-*.jar app.jar
USER 10001:10001
EXPOSE 8080
ENV JAVA_OPTS="-Xmx256m"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
