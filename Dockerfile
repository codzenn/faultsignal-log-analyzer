FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml checkstyle.xml ./
RUN mvn --batch-mode dependency:go-offline
COPY src ./src
COPY config ./config
COPY examples ./examples
COPY scripts/generate-test-logs.sh ./scripts/generate-test-logs.sh
RUN mvn --batch-mode verify

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S faultsignal && adduser -S -G faultsignal faultsignal
WORKDIR /app
COPY --from=build /build/target/faultsignal.jar /app/faultsignal.jar
COPY --from=build /build/config /app/config
USER faultsignal
ENTRYPOINT ["java", "-Xms4m", "-Xmx32m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=16m", "-Xss256k", "-jar", "/app/faultsignal.jar"]
CMD ["--help"]
