FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
RUN mkdir -p /root/.m2 && printf '%s\n' \
  '<settings><mirrors><mirror><id>google-maven-central</id><name>GCS Maven Central mirror</name><url>https://maven-central.storage-download.googleapis.com/maven2</url><mirrorOf>central</mirrorOf></mirror></mirrors></settings>' \
  > /root/.m2/settings.xml
COPY pom.xml .
RUN mvn -B dependency:go-offline
COPY src ./src
RUN mvn -B clean package -DskipTests

FROM eclipse-temurin:21-jre
LABEL org.opencontainers.image.source="https://github.com/raster-labs/DICOM_HUB"
LABEL org.opencontainers.image.description="Raster - DICOM Integration HUB Backend (API, DICOM Storage SCP & Workers)"
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends curl tesseract-ocr tesseract-ocr-eng && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /var/dicomhub/storage/original-repo \
                /var/dicomhub/storage/working-copies \
                /var/dicomhub/storage/ai-results \
                /var/dicomhub/storage/ris-telerad-reports
COPY --from=build /workspace/target/dicom-hub-backend-*.jar /app/app.jar
EXPOSE 8080 11112
HEALTHCHECK --interval=15s --timeout=5s --start-period=30s --retries=5 \
  CMD curl -fsS http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
