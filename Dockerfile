FROM node:24-alpine AS page
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN npm ci --no-fund --no-audit
COPY web .
RUN npm run build

FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
COPY --from=page /src/src/main/resources/static src/main/resources/static
RUN mvn -B -q package -DskipTests && java -Djarmode=tools -jar target/*.jar extract --destination /app && mv /app/*.jar /app/app.jar

FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
COPY --from=build /app .
RUN adduser -D app
USER app
# Sized for 512 MB and 0.1 CPU: the simplest garbage collector and the quick compiler only.
ENV JAVA_TOOL_OPTIONS="-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:MaxRAMPercentage=50"
CMD ["java", "-jar", "app.jar"]
