FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /src
COPY pom.xml ./
RUN mvn -q -B dependency:go-offline
COPY src ./src
# Les tests demandent PostgreSQL : ils tournent en CI, pas pendant la construction de l'image.
RUN mvn -q -B package -Dmaven.test.skip=true \
 && java -Djarmode=tools -jar target/guichet.jar extract --destination /app

FROM eclipse-temurin:21-jre-alpine
RUN adduser -D -H app
WORKDIR /app
COPY --from=build /app ./
USER app
EXPOSE 8083
HEALTHCHECK --interval=10s --timeout=3s --start-period=40s CMD wget -qO- http://127.0.0.1:8083/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "guichet.jar"]
