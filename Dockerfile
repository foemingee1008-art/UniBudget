# UniBudget backend: container image for free-tier hosting (Render).
# Build stage: compile with the Maven wrapper. Run stage: JRE only, non-root user.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /app
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -q -B dependency:go-offline
COPY src src
RUN ./mvnw -q -B package -DskipTests

FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --uid 10001 unibudget
COPY --from=build /app/target/unibudget-*.jar /app/app.jar
USER unibudget
# Free instances have ~512 MB RAM: cap the heap and use a small-footprint GC.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -XX:TieredStopAtLevel=1"
EXPOSE 8080
CMD ["java", "-jar", "/app/app.jar"]
