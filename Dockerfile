FROM eclipse-temurin:8-jre-jammy
LABEL maintainer="kdyzm"

ENV TZ=PRC TROJAN_DATA_DIR=/app/data
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone

WORKDIR /app
ADD target/trojan-client-*.jar /app/app.jar

ENTRYPOINT ["sh","-c","exec java $JAVA_OPTS -jar /app/app.jar"]