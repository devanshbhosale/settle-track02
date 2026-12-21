FROM node:22-alpine AS ui
WORKDIR /app/ui
COPY ui/package*.json ./
RUN npm ci --no-audit --no-fund
COPY ui/ .
RUN npm run build

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src/ src/
COPY output/ output/
COPY --from=ui /app/src/main/resources/static/ src/main/resources/static/
RUN mvn -B package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/settle-1.0-app.jar app.jar
USER 10001
ENTRYPOINT ["java","-Xmx256m","-jar","app.jar"]

