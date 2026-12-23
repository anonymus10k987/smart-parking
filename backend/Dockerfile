# syntax=docker/dockerfile:1.7
# Stage 1: Build the React 19 SPA so the unified Spring Boot JAR serves both / and /classic
FROM node:22-alpine AS frontend-build
WORKDIR /frontend
COPY frontend/package*.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

# Stage 2: Build the Spring Boot 4 / Java 21 backend JAR (skip tests during image build; run in CI)
FROM eclipse-temurin:21-jdk-alpine AS backend-build
WORKDIR /app
COPY backend/pom.xml backend/mvnw backend/mvnw.cmd ./
COPY backend/.mvn ./.mvn
RUN chmod +x ./mvnw && ./mvnw -B -q dependency:go-offline
COPY backend/src ./src
COPY --from=frontend-build /frontend/dist ./src/main/resources/static
RUN ./mvnw -B -DskipTests clean package

# Stage 3: Minimal production runtime (keeps image slim for ECR Free Tier)
FROM eclipse-temurin:21-jre-alpine AS runtime
RUN addgroup -S spring && adduser -S spring -G spring && \
    mkdir -p /app/media && chown -R spring:spring /app
WORKDIR /app
COPY --from=backend-build /app/target/smart-parking-*.jar /app/app.jar
USER spring

EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-ea -XX:MaxRAMPercentage=65.0 -XX:+UseSerialGC -Djava.security.egd=file:/dev/./urandom"
ENV SPRING_PROFILES_ACTIVE="cloud"
HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8080/api/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
