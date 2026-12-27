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
# Les tests demandent PostgreSQL : ils tournent en CI, pas pendant la construction de l'image.
RUN mvn -q -B package -Dmaven.test.skip=true

FROM eclipse-temurin:21-jre-alpine
RUN adduser -D -H app && mkdir /data && chown app /data
ENV LC_ALL=C.UTF-8 DATA_DIR=/data
WORKDIR /app
COPY --from=java /java/target/loupe.jar ./
USER app
VOLUME /data
EXPOSE 8086
HEALTHCHECK --interval=10s --timeout=3s --start-period=40s CMD wget -qO- http://127.0.0.1:8086/api/health || exit 1
# Le reste de la mémoire sert aux programmes qui lisent les fichiers, et au cache disque de l'index.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=40", "-jar", "loupe.jar"]
