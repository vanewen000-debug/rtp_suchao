FROM maven:3.9.9-eclipse-temurin-11 AS builder

WORKDIR /build
COPY pom.xml ./
RUN mvn -q -DskipTests dependency:go-offline

COPY src ./src
RUN mvn -q -DskipTests package

FROM eclipse-temurin:11-jre

RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg ca-certificates tzdata \
    && rm -rf /var/lib/apt/lists/*

ENV TZ=Asia/Shanghai
WORKDIR /app

COPY --from=builder /build/target/live-broadcast-hub-java-backend-1.0.0.jar app.jar

EXPOSE 8080
CMD ["java", "-jar", "/app/app.jar"]
