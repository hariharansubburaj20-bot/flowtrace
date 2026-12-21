FROM maven:3.10.2-eclipse-temurin-27-alpine AS build
WORKDIR /workspace

# Install FlowTrace Java 21 SDK into local Maven repository
COPY sdk /workspace/sdk
RUN mvn -B -f /workspace/sdk/pom.xml install -DskipTests

# Build FinTech Sandbox application
COPY demo/fintech-sandbox /workspace/demo
RUN mvn -B -f /workspace/demo/pom.xml clean package -DskipTests

FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache curl \
    && addgroup -S sandbox && adduser -S sandbox -G sandbox
USER sandbox
WORKDIR /app
COPY --from=build /workspace/demo/target/*.jar app.jar
COPY --chown=sandbox:sandbox demo/fintech-sandbox/entrypoint.sh /app/entrypoint.sh
RUN sed -i 's/\r$//' /app/entrypoint.sh && chmod +x /app/entrypoint.sh
EXPOSE 8090
ENTRYPOINT ["/app/entrypoint.sh"]
