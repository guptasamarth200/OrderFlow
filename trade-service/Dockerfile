FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY . .
RUN mvn -pl trade-service -am package -DskipTests
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/trade-service/target/*.jar app.jar
ENTRYPOINT ["java","-jar","/app/app.jar"]
