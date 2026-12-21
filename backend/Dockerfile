# Multi-stage Java 21 production image for FlowTrace backend services
# Build with: docker build --build-arg MODULE=flowtrace-api -t flowtrace-api ./backend
FROM maven:3.10.2-eclipse-temurin-27-alpine AS build
ARG MODULE=flowtrace-api
WORKDIR /workspace
COPY pom.xml .
COPY flowtrace-common/pom.xml flowtrace-common/
COPY flowtrace-api/pom.xml flowtrace-api/
COPY flowtrace-ingestion/pom.xml flowtrace-ingestion/
COPY flowtrace-processor/pom.xml flowtrace-processor/
COPY . .
RUN --mount=type=cache,target=/root/.m2 mvn -B -pl ${MODULE} -am clean package -DskipTests

FROM eclipse-temurin:21-jre-alpine
ARG MODULE=flowtrace-api
RUN apk add --no-cache curl procps \
    && addgroup -S flowtrace && adduser -S flowtrace -G flowtrace
USER flowtrace
WORKDIR /app
COPY --from=build /workspace/${MODULE}/target/*.jar app.jar
ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS:--XX:+UseG1GC -XX:MaxRAMPercentage=70.0} -jar /app/app.jar"]
