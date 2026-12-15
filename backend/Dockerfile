# 백엔드 이미지 (결정 019 A, 020). 공식 Maven·Temurin 이미지만 쓴다.
# 테스트는 이미지 빌드에서 돌리지 않는다(MySQL 통합 테스트는 Docker 안에서 Docker를 띄워야 해서). 테스트는 README의 명령으로 따로 실행한다.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY src src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/moimyeon-api-*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
