FROM node:22-alpine AS web
WORKDIR /web
COPY web/package*.json ./
RUN npm ci
COPY web/ ./
RUN npm run build -- --outDir /web/dist

FROM maven:3.9-eclipse-temurin-21-alpine AS java
WORKDIR /java
COPY server/pom.xml ./
RUN mvn -q -B dependency:go-offline
COPY server/src src
COPY --from=web /web/dist src/main/resources/public
# Les tests tournent en CI, pas pendant la construction de l'image.
RUN mvn -q -B package -Dmaven.test.skip=true

FROM eclipse-temurin:21-jre-alpine
RUN adduser -D -H app && for n in 1 2 3 4 5 6; do install -d -o app -g app /disques/$n; done
ENV LC_ALL=C.UTF-8
WORKDIR /app
COPY --from=java /java/target/silo.jar ./
USER app
EXPOSE 8089
HEALTHCHECK --interval=10s --timeout=3s --start-period=20s CMD wget -qO- http://127.0.0.1:8089/-/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "silo.jar"]
