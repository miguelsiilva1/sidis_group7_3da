# One image per AISafe service, built from the whole multi-module project:
#
#   docker build --build-arg SERVICE=airports-routes -t aisafe/airports-routes .
#
# Two stages: the JDK and Maven compile the service (and the common module it needs); only the
# resulting jar goes into a JRE image, which runs it as an unprivileged user.

# --- build ---
FROM eclipse-temurin:25-jdk AS build
ARG SERVICE
WORKDIR /src
# Every module (Maven needs all those the parent lists); only SERVICE and common are compiled
COPY . .
# locked: two services built at the same time would write to the same Maven cache
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    ./mvnw -B -q --no-transfer-progress -pl ${SERVICE} -am package -DskipTests -Djib.skip=true \
    && cp ${SERVICE}/target/${SERVICE}-*.jar /app.jar

# --- run ---
FROM eclipse-temurin:25-jre
RUN groupadd --system --gid 10001 aisafe \
    && useradd --system --uid 10001 --gid aisafe --home-dir /app --shell /usr/sbin/nologin aisafe \
    && mkdir -p /app /data && chown aisafe:aisafe /app /data
WORKDIR /app
COPY --from=build --chown=aisafe:aisafe /app.jar app.jar
USER 10001:10001
# /data holds each replica's H2 database (a volume in Kubernetes)
VOLUME /data
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
