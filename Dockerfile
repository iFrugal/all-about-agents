# Self-hosted agents server. Multi-stage: build with Maven on JDK 25, run on a JRE as a non-root user.
FROM maven:3.10.2-eclipse-temurin-27 AS build
WORKDIR /src
COPY . .
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --home /var/lib/all-about-agents agents && mkdir -p /var/lib/all-about-agents /workspace && chown -R agents /var/lib/all-about-agents
COPY --from=build /src/agents-server/target/all-about-agents.jar /opt/all-about-agents/all-about-agents.jar
USER 10001
ENV AGENTS_HOME=/var/lib/all-about-agents AGENTS_WORKSPACE=/workspace AGENTS_BIND=0.0.0.0 AGENTS_PORT=8787 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8787
ENTRYPOINT ["java", "-jar", "/opt/all-about-agents/all-about-agents.jar", "serve"]
