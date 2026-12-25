FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /build
COPY .mvn/wrapper/maven-wrapper.properties .mvn/wrapper/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw --version
# Resolve the compile classpath before copying sources, without downloading test fixtures.
RUN ./mvnw -B -ntp -Dmaven.test.skip=true compile
COPY src/main/ src/main/
RUN ./mvnw -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY --from=build /build/target/tomato-live-*.jar /app/app.jar
USER 10001:10001
# Leave room for native buffers, class metadata, thread stacks and compiled code.
ENTRYPOINT ["java","-XX:+UseContainerSupport","-XX:InitialRAMPercentage=10","-XX:MaxRAMPercentage=40","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-XX:ReservedCodeCacheSize=64m","-XX:MaxDirectMemorySize=48m","-Xss512k","-XX:+ExitOnOutOfMemoryError","-jar","/app/app.jar"]
