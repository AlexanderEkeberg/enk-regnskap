# Bygg: Maven + JDK 21
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY . .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

# Kjør: bare JRE 21, egen bruker uten root
FROM eclipse-temurin:21-jre-alpine
# Siste sikkerhetsrettelser hentes hver gang bildet bygges uten mellomlager
RUN apk upgrade --no-cache \
    && apk add --no-cache poppler-utils tesseract-ocr tesseract-ocr-data-eng tesseract-ocr-data-nor \
    && addgroup -S regnskap && adduser -S regnskap -G regnskap
WORKDIR /app
COPY --from=build /build/app/target/regnskap.jar app.jar
USER regnskap
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-Xmx384m -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
ENV REGNSKAP_OCR_LINUX_LIMITS=true
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
