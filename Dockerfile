# One image for each service: docker build --build-arg SERVICE=payouts .
# The JAR is built by Gradle before, so the image needs no build tools.
FROM eclipse-temurin:25-jre-alpine
ARG SERVICE
RUN adduser -D -H nirnay
COPY nirnay-${SERVICE}/build/libs/nirnay-${SERVICE}-0.1.0-SNAPSHOT.jar /app.jar
USER nirnay
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "/app.jar"]
