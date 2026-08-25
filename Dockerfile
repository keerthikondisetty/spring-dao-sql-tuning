# Multi-stage. The build stage carries Maven, the JDK and the whole dependency
# cache; none of that belongs in the image you run.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# The pom alone first, so editing a source file does not re-resolve every
# dependency. go-offline warms the cache in its own layer.
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -q clean package -DskipTests

# JRE, not JDK. The runtime image has no compiler, no javadoc tool and no
# jshell for anyone who gets a foothold to use.
FROM eclipse-temurin:21-jre-alpine

RUN addgroup -S app && adduser -S -G app -u 10001 app

WORKDIR /app
COPY --from=build --chown=app:app /build/target/*.jar app.jar

USER app

EXPOSE 8080

# MaxRAMPercentage, never a fixed -Xmx.
#
# The JVM reads the cgroup limit, so a percentage follows the container's
# memory limit wherever it is deployed. A hard-coded -Xmx512m in an image that
# later runs with a 256Mi limit is an OOMKill with no OutOfMemoryError in the
# log, and exit code 137 rather than anything that mentions Java.
#
# 70 rather than 75+, because heap is not the only thing the JVM allocates:
# metaspace, code cache, thread stacks and direct buffers all live outside it
# and all count against the container limit.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError"

# ExitOnOutOfMemoryError above is deliberate. Without it a heap exhaustion
# leaves the process alive but useless, still passing a TCP health check while
# every request times out.

HEALTHCHECK --interval=30s --timeout=3s --start-period=40s --retries=3 \
    CMD wget -qO- http://localhost:8080/actuator/health/readiness || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
