# ---- Build stage: compile and package the jar (tests run in CI, not here) ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src/ src/
RUN ./mvnw -B -q package -DskipTests

# ---- Runtime stage: only a JRE and the jar ----
FROM eclipse-temurin:21-jre
WORKDIR /app
# Run as a non-root user.
RUN useradd --system --uid 1001 taskrelay
USER taskrelay
COPY --from=build /src/target/taskrelay-*.jar app.jar
EXPOSE 8080
# exec form: Java is PID 1 and receives SIGTERM directly, so graceful shutdown works on "docker stop".
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
