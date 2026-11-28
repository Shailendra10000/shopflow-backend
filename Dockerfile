# ---------- Stage 1: build the jar inside Docker ----------
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
# fix Windows line endings, make mvnw runnable, download dependencies (cached)
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src src
RUN ./mvnw -B -q package -DskipTests

# ---------- Stage 2: small runtime image ----------
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 shopflow
COPY --from=build /src/target/*.jar app.jar
USER shopflow
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]