# =========================
# Stage 1: Build application
# =========================
FROM maven:3.10-eclipse-temurin-25 AS build

WORKDIR /workspace

# Copy pom.xml trước để tận dụng Docker layer cache
COPY pom.xml .

# Download dependencies
RUN mvn -B -ntp dependency:go-offline

# Copy source code
COPY src ./src

# Build executable JAR
RUN mvn -B -ntp -DskipTests package


# =========================
# Stage 2: Run application
# =========================
FROM eclipse-temurin:25-jre AS runtime

WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# Create non-root user for security
RUN groupadd --system --gid 10001 app \
    && useradd --system \
       --uid 10001 \
       --gid app \
       --home-dir /app \
       app

# Copy executable JAR from build stage
COPY --from=build --chown=10001:10001 \
    /workspace/target/*.jar app.jar

USER 10001:10001

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]