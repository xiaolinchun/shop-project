# online-shop-6.0 后端镜像（多阶段自包含构建，GitHub Actions / 本机 Docker 均可直接构建）
# 注意：src/main/resources/application-local.yml 被 .dockerignore 排除，DeepSeek Key 等密钥不进镜像，运行时用环境变量注入
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY src ./src
RUN mvn -q -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre
ENV TZ=Asia/Shanghai
WORKDIR /app
RUN mkdir -p /app/uploads
COPY --from=build /src/target/online-shop-4.0.0.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
