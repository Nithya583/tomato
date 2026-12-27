# ==============================================================================
# Stage 1: Build the Spring Boot fat JAR with Maven
# ==============================================================================
FROM maven:3.9.9-eclipse-temurin-17 AS builder
WORKDIR /app

# Copy pom.xml first to leverage Docker layer caching for dependencies
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy source code and build
COPY src ./src
RUN mvn clean package -DskipTests -B

# ==============================================================================
# Stage 2: Minimal runtime image running as non-root user
# ==============================================================================
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

RUN addgroup -S tomato && adduser -S tomato -G tomato
COPY --from=builder /app/target/tomato-live-1.0.0.jar app.jar
RUN chown -R tomato:tomato /app
USER tomato

EXPOSE 8080

HEALTHCHECK --interval=15s --timeout=5s --start-period=30s --retries=3 \
  CMD wget -qO- http://localhost:8080/actuator/health | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
