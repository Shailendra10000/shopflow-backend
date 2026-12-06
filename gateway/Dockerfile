# Build from the REPOSITORY ROOT, because the Maven wrapper lives there:
#   docker build -f gateway/Dockerfile -t shopflow-gateway .
#
# Mirrors the service's Dockerfile: dependencies are resolved before the sources are copied,
# so a code change does not re-download the world.

# ---------- Stage 1: build the jar inside Docker ----------
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw ./
COPY gateway/pom.xml gateway/pom.xml
# fix Windows line endings, make mvnw runnable, download dependencies (cached)
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw && ./mvnw -B -q -f gateway/pom.xml dependency:go-offline
COPY gateway/src gateway/src
RUN ./mvnw -B -q -f gateway/pom.xml package -DskipTests

# ---------- Stage 2: small runtime image ----------
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 shopflow
COPY --from=build /src/gateway/target/*.jar app.jar
USER shopflow
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
