FROM node:22-alpine AS web
WORKDIR /web
COPY web/package*.json ./
RUN npm ci
COPY web/ ./
RUN npm run build -- --outDir /web/dist

FROM maven:3.9-eclipse-temurin-21-alpine AS java
WORKDIR /java
COPY pom.xml ./
COPY server/pom.xml server/
COPY runner/pom.xml runner/
RUN mvn -q -B dependency:go-offline
COPY server/src server/src
COPY runner/src runner/src
COPY --from=web /web/dist server/src/main/resources/public
# Les tests demandent PostgreSQL et git : ils tournent en CI, pas pendant la construction de l'image.
RUN mvn -q -B package -Dmaven.test.skip=true

# Exécuteur : pilote le Docker de la machine, où chaque travail a son propre conteneur.
FROM eclipse-temurin:21-jre-alpine AS runner
ENV LC_ALL=C.UTF-8 EXECUTOR=docker
COPY --from=docker:28-cli /usr/local/bin/docker /usr/local/bin/docker
WORKDIR /app
COPY --from=java /java/runner/target/enclume-runner.jar ./
ENTRYPOINT ["java", "-Xmx256m", "-jar", "enclume-runner.jar"]

FROM eclipse-temurin:21-jre-alpine AS server
RUN adduser -D -H app && mkdir /data && chown app /data
ENV LC_ALL=C.UTF-8 DATA_DIR=/data
WORKDIR /app
COPY --from=java /java/server/target/enclume-server.jar ./
USER app
VOLUME /data
EXPOSE 8085
HEALTHCHECK --interval=10s --timeout=3s --start-period=40s CMD wget -qO- http://127.0.0.1:8085/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "enclume-server.jar"]
