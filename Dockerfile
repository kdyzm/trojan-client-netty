FROM openjdk:8-jre-slim
MAINTAINER kdyzm

ENV TZ=PRC TROJAN_DATA_DIR=/app/data
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone

WORKDIR /app
ADD target/trojan-client-*.jar /app/app.jar
ADD config.example.yml users.properties.example pac.txt.example /app/

VOLUME ["/app/data"]

ENTRYPOINT ["sh","-c","java $JAVA_OPTS -jar /app/app.jar"]
