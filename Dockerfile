# syntax=docker/dockerfile:1
#
# The print workflow lab as one image: Tomcat 10.1 on Java 21 serving the WAR, plus a `printlab`
# command for the app's command-line tools (generate, generate-afp, dump-afp, ...). See PRD-18.
#
#   docker compose up                      # with PostgreSQL; see docker-compose.yml
#   docker compose exec app printlab generate 50 /data/hotfolder/pdf/run.pdf 5
#
# Every base image is pinned to a multi-platform digest with an arm64 variant (PRD-20), and the
# build stage runs on the build machine's own platform, so a cross-build never emulates Maven.

# --- Build: the WAR, without tests (CI runs them in its own stages) ---
FROM --platform=$BUILDPLATFORM eclipse-temurin:21.0.13_9-jdk-noble@sha256:bc12ebd88ffa6dda0092940e179365b05aef8d813b867f9df5a1f168c9a44feb AS build
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY src/main src/main
RUN --mount=type=cache,target=/root/.m2 \
    sh ./mvnw -B -q -DskipTests package

# --- Runtime: Tomcat, which already carries a JDK 21 ---
FROM tomcat:10.1.62-jdk21-temurin-noble@sha256:1c44b4cf0c530ac7e2e03a1fa0a00289fe90690d4583be3ddeabe13cc5e05196

# Fonts for Java2D (the barcode and overlay drawing), as in the CI image; curl for the health check.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl fontconfig fonts-liberation fonts-dejavu-core \
    && rm -rf /var/lib/apt/lists/*

# The WAR goes in unpacked as the ROOT app, so `printlab` can use its classes before Tomcat has
# started (Tomcat would unpack ROOT.war only on startup).
RUN rm -rf /usr/local/tomcat/webapps/*
COPY --from=build /src/target/print-workflow-lab.war /tmp/ROOT.war
RUN mkdir /usr/local/tomcat/webapps/ROOT \
    && cd /usr/local/tomcat/webapps/ROOT \
    && jar xf /tmp/ROOT.war \
    && rm /tmp/ROOT.war

COPY --chmod=755 docker/printlab /usr/local/bin/printlab

# PRINTLAB_HOME holds config/, workflows/, hotfolder/, work/, output/ and error/ (Compose mounts
# them). The heap is three quarters of the container's memory limit instead of Java's default
# quarter: the PDF splitters want 64 MB + 1.8 KB per object of the input (README, "Memory and
# large files"). CATALINA_OPTS applies to Tomcat only, not to `printlab`.
ENV PRINTLAB_HOME=/data \
    CATALINA_OPTS="-XX:MaxRAMPercentage=75"

# Tomcat and `printlab` run as `printlab` (uid and gid 1000), not root: a file in a hot folder is
# never trusted, and the app refuses links there anyway (PRD-18). The base image's `ubuntu` user
# already has 1000, the usual owner of a Linux user's checkout and of the Jenkins workspace, so
# it is renamed rather than a second user added, and loses that user's extra groups (sudo, adm,
# ...). Tomcat's logs/, temp/ and work/ are already writable by anyone; the app itself
# (webapps/ROOT) stays read-only, owned by root.
RUN usermod -l printlab -d /home/printlab -m -G "" ubuntu \
    && groupmod -n printlab ubuntu \
    && mkdir -p /data/hotfolder/pdf /data/hotfolder/afp /data/hotfolder/afp-legacy \
        /data/work /data/output /data/error \
    && chown -R printlab:printlab /data

# Tomcat's own error pages (for requests it refuses before the app sees them) name no version and
# show no report. The app answers its own errors without them (SecurityFilter).
RUN sed -i 's|</Host>|  <Valve className="org.apache.catalina.valves.ErrorReportValve" showReport="false" showServerInfo="false" />\n      </Host>|' \
        /usr/local/tomcat/conf/server.xml \
    && grep -q 'showServerInfo="false"' /usr/local/tomcat/conf/server.xml

USER printlab

EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=3 \
    CMD curl -fs http://localhost:8080/api/health | grep -q '"status":"UP"' || exit 1
