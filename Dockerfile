FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml ./
RUN set -eu; for attempt in 1 2 3; do \
      if mvn -B -U -Dmaven.wagon.http.retryHandler.count=3 dependency:go-offline; then break; fi; \
      if [ "$attempt" -eq 3 ]; then exit 1; fi; \
      sleep 5; \
    done
COPY src ./src
RUN set -eu; for attempt in 1 2 3; do \
      if mvn -B -U -Dmaven.wagon.http.retryHandler.count=3 -DskipTests package; then break; fi; \
      if [ "$attempt" -eq 3 ]; then exit 1; fi; \
      sleep 5; \
    done

FROM eclipse-temurin:17-jre
WORKDIR /app
RUN groupadd --system app && useradd --system --gid app app
COPY --from=build /app/target/kami-proxy.jar /app/app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-Xms128m", "-Xmx384m", "-jar", "/app/app.jar"]
