# Self-hosted aeval server. Multi-stage: build with Maven on JDK 25, run on a JRE as a non-root user.
FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /src
COPY . .
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --home /var/lib/aeval aeval && mkdir -p /var/lib/aeval /workspace && chown -R aeval /var/lib/aeval
COPY --from=build /src/aeval-app/target/aeval.jar /opt/aeval/aeval.jar
USER 10001
ENV AEVAL_HOME=/var/lib/aeval AEVAL_WORKSPACE=/workspace AEVAL_BIND=0.0.0.0 AEVAL_PORT=8787 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8787
ENTRYPOINT ["java", "-jar", "/opt/aeval/aeval.jar", "serve"]
