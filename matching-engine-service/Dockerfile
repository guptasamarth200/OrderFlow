FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY . .
RUN mvn -pl matching-engine-service -am package -DskipTests
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/matching-engine-service/target/*.jar app.jar
ENTRYPOINT ["java","-jar","/app/app.jar"]
