FROM maven:3.9.13-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src/main src/main
RUN mvn --batch-mode --no-transfer-progress -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/target/apibridge-0.1.0-SNAPSHOT.jar /app/apibridge.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/apibridge.jar"]
