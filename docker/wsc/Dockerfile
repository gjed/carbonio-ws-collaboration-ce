FROM --platform=$BUILDPLATFORM docker.io/library/maven:3.10-eclipse-temurin-21 AS local-dev

ARG TARGETPLATFORM
ARG BUILDPLATFORM

WORKDIR /app

FROM --platform=$BUILDPLATFORM docker.io/library/maven:3.10-eclipse-temurin-21 AS deps

ARG TARGETPLATFORM
ARG BUILDPLATFORM

WORKDIR /app
RUN echo "Current directory is:" && pwd
COPY pom.xml .
COPY carbonio-ws-collaboration-openapi/pom.xml carbonio-ws-collaboration-openapi/
COPY carbonio-ws-collaboration-core/pom.xml carbonio-ws-collaboration-core/
COPY carbonio-ws-collaboration-boot/pom.xml carbonio-ws-collaboration-boot/
COPY carbonio-ws-collaboration-it/pom.xml carbonio-ws-collaboration-it/

# Download external dependencies
RUN --mount=type=cache,target=/root/.m2 mvn dependency:go-offline -B

FROM deps AS openapi

WORKDIR /app

COPY carbonio-ws-collaboration-openapi/src carbonio-ws-collaboration-openapi/src

RUN --mount=type=cache,target=/root/.m2 \
    mvn install -N -DskipTests && \
    mvn -pl 'carbonio-ws-collaboration-openapi' install -DskipTests

FROM openapi AS build

WORKDIR /app


COPY carbonio-ws-collaboration-core/ carbonio-ws-collaboration-core/
COPY carbonio-ws-collaboration-boot/ carbonio-ws-collaboration-boot/
COPY carbonio-ws-collaboration-it/ carbonio-ws-collaboration-it/

# Build the application (openapi will be resolved from local repository)
RUN --mount=type=cache,target=/root/.m2 mvn -pl '!carbonio-ws-collaboration-openapi' package -DskipTests

FROM gcr.io/distroless/java21-debian12 AS final

WORKDIR /app

COPY --from=build /app/carbonio-ws-collaboration-boot/target/carbonio-ws-collaboration-ce-*-fatjar.jar app.jar

USER nonroot

# Expose the application port (default Jetty port) and debug port
EXPOSE 8080 5005

# Set environment variables
ENV JDK_JAVA_OPTIONS="-Djava.net.preferIPv4Stack=true -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005 -Xms1024m -Xmx2048m -XX:+UseZGC" \
    TZ=UTC

ENV JDK_JAVA_OPTIONS="-Djava.net.preferIPv4Stack=true -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005 -Xms1024m -Xmx2048m -XX:+UseZGC"

# Run the application
ENTRYPOINT ["java", "--enable-preview", "-jar", "app.jar"]
