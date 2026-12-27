FROM node:22-alpine AS web
WORKDIR /web
COPY web/package*.json ./
RUN npm ci
COPY web/ ./
RUN npm run build -- --outDir /web/dist

FROM maven:3.9-eclipse-temurin-21-alpine AS server
WORKDIR /server
COPY server/pom.xml ./
RUN mvn -q -B dependency:go-offline
COPY server/src ./src
COPY --from=web /web/dist ./src/main/resources/META-INF/resources
# Les tests demandent PostgreSQL : ils tournent en CI, pas pendant la construction de l'image.
RUN mvn -q -B package -Dmaven.test.skip=true

FROM eclipse-temurin:21-jre-alpine
RUN adduser -D -H app
WORKDIR /app
COPY --from=server /server/target/quarkus-app ./
USER app
EXPOSE 8082
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s CMD wget -qO- http://127.0.0.1:8082/q/health/ready || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "quarkus-run.jar"]
