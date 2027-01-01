# Builds any of the apps in this repo:
#   docker build --build-arg MODULE=gateway     --build-arg JAR=toolgate        -t toolgate .
#   docker build --build-arg MODULE=demo-server --build-arg JAR=notes-server    -t notes-server .
#   docker build --build-arg MODULE=attack-lab  --build-arg JAR=attack-lab-exec -t toolgate-attack-lab .
#   (add --target lab-gateway to the gateway build for the attack lab's copy of toolgate)
# The jars are the same on every processor, so a build for another one compiles on this machine's own.
FROM --platform=$BUILDPLATFORM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY gateway/pom.xml gateway/
COPY demo-server/pom.xml demo-server/
COPY attack-lab/pom.xml attack-lab/
RUN mvn -B -q -pl gateway,demo-server,attack-lab -am dependency:go-offline || true
COPY attack-lab attack-lab
COPY gateway gateway
COPY demo-server demo-server
RUN mvn -B -q -DskipTests package

FROM eclipse-temurin:21-jre AS app
ARG MODULE
ARG JAR
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY --from=build /src/${MODULE}/target/${JAR}.jar app.jar
USER app
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]

# toolgate for the attack lab: the same image plus the lab jar, which toolgate starts as the lab's
# local (stdio) MCP server. Never use this one outside the lab.
#   docker build --build-arg MODULE=gateway --build-arg JAR=toolgate --target lab-gateway -t toolgate-lab .
FROM app AS lab-gateway
COPY --from=build /src/attack-lab/target/attack-lab-exec.jar /opt/toolgate-lab/attack-lab.jar

# The default target: the plain image.
FROM app
