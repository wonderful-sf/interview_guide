# 在宿主机使用 Java25/Maven 执行 package，避免在镜像中重复下载构建依赖。
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY app/target/interview_guide-0.0.1-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
