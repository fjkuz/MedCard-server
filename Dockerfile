FROM gradle:8.13-jdk21 AS build
WORKDIR /workspace
COPY build.gradle settings.gradle ./
COPY src ./src
RUN gradle --no-daemon installDist
FROM eclipse-temurin:21-jre
COPY --from=build /workspace/build/install/medcard-server /opt/medcard
ENV SERVER_ADDRESS=0.0.0.0 JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=55 -XX:ActiveProcessorCount=2"
USER 10001
CMD ["/opt/medcard/bin/medcard-server"]
