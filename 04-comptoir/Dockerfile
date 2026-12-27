FROM node:22-alpine AS web
WORKDIR /web
COPY web/package*.json ./
RUN npm ci
COPY web/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-21-alpine AS server
WORKDIR /server
COPY server/pom.xml ./
RUN mvn -q -B dependency:go-offline
COPY server/src ./src
COPY --from=web /web/dist ./src/main/resources/static
# Les tests demandent PostgreSQL : ils tournent en CI, pas pendant la construction de l'image.
RUN mvn -q -B package -Dmaven.test.skip=true \
 && java -Djarmode=tools -jar target/comptoir.jar extract --destination /app

FROM eclipse-temurin:21-jre-alpine
RUN adduser -D -H app
WORKDIR /app
COPY --from=server /app ./
USER app
EXPOSE 8081
HEALTHCHECK --interval=10s --timeout=3s --start-period=40s CMD wget -qO- http://127.0.0.1:8081/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "comptoir.jar"]
