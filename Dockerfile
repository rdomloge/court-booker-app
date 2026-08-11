FROM alpine:3.19 AS maven-builder

RUN apk add --no-cache openjdk21-jdk maven

RUN echo Break caching

WORKDIR /build
COPY pom.xml .
RUN mvn dependency:resolve dependency:resolve-plugins -q

COPY src ./src
RUN mvn clean package -DskipTests -q && \
    mv target/court-booker-*.jar /build/app.jar

# Runtime stage
FROM alpine:3.19

RUN apk add --no-cache openjdk21-jre

WORKDIR /app

RUN addgroup -S app && adduser -S app -G app
COPY --from=maven-builder --chown=app:app /build/app.jar .

USER app
EXPOSE 8080

ENTRYPOINT ["java", \
  "-Xms64m", \
  "-Xmx256m", \
  "-XX:+UseG1GC", \
  "-XX:MaxGCPauseMillis=200", \
  "-XX:+HeapDumpOnOutOfMemoryError", \
  "-XX:HeapDumpPath=/tmp", \
  "-jar", \
  "app.jar"]
