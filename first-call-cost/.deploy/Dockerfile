FROM eclipse-temurin:17-jre-jammy

WORKDIR /app
ARG JAR_FILE=build/libs/*.jar
COPY ${JAR_FILE} app.jar

EXPOSE 8080
# 힙 OOM 이면 프로세스를 끝내 restart: always 가 다시 띄우게 한다. 2026-11-20 장애 때 OOM 뒤에도 JVM 이 살아 있어 4시간 반 응답이 없었다.
# 힙 덤프는 /logs(호스트 ~/maru/.deploy/logs)에 java_pid1.hprof 하나만 남는다. 같은 이름이 있으면 새로 쓰지 않으므로 확인 뒤 지운다
ENTRYPOINT ["java","-XX:+ExitOnOutOfMemoryError","-XX:+HeapDumpOnOutOfMemoryError","-XX:HeapDumpPath=/logs","-jar","/app/app.jar"]
