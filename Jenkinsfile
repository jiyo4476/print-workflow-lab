// Jenkins pipeline for print-workflow-lab, the project's only CI: build and test every branch and
// pull request, and deploy `main` to the Docker daemon behind Jenkins.
//
// Meant for a multibranch job (docs/CI.md has the setup), which also reports each build to GitHub
// as a commit status. It still runs as a plain "Pipeline script from SCM" job, which builds the
// BRANCH parameter. The script checks the repository out itself in either case, which is why
// skipDefaultCheckout is set.
//
// Jenkins runs in a container and reaches Docker through the dind sidecar (DOCKER_HOST is
// tcp://docker:2376, set in the Jenkins compose file). Every stage runs in a pinned container
// with its own JDK or Node, and the app is deployed as a container on that same dind daemon. It
// is reachable from Jenkins at http://docker:<HOST_PORT>/; dind publishes no ports to the host.
//
// This file holds no credentials. Anything secret belongs in the Jenkins credential store.
//
// Needs plugins: Pipeline, Git, GitHub Branch Source, Docker Pipeline, Credentials Binding, JUnit,
// Timestamper.
//
// Pinned versions (update them together, and keep pom.xml, the Dockerfile and
// docker-compose.yml in step):
//   JDK     eclipse-temurin 21.0.13_9 (Ubuntu noble)   builds and tests the WAR (also the
//                                                       Dockerfile's build stage)
//   Node    26.13.1 LTS "Lithium" (Alpine)              runs the dashboard's Mocha tests
//   Tomcat  10.1.62 on Temurin 21 (Ubuntu noble)        the Dockerfile's runtime stage
//   PostgreSQL 17 (Alpine)                              repository tests and docker-compose.yml
//
// The Jenkins image needs the Docker CLI with the Compose v2 plugin (`docker compose`) for the
// Compose smoke test.

// Only `main` deploys. BRANCH_NAME is set by a multibranch job; a pull request's build is named
// PR-<number>, so it never reaches the deploy stages or the database credential they use.
def deploys() {
    return params.DEPLOY && (!env.BRANCH_NAME || env.BRANCH_NAME == 'main')
}

// Puts back the container the deploy set aside, with the image and settings it was started with.
// The Deploy and Smoke test stages both use it, so a failure in either restores the old app. If
// the deploy failed before setting it aside, the old app is still running and nothing changes.
def rollbackToPrevious() {
    sh '''
        if docker container inspect "$APP_NAME-previous" >/dev/null 2>&1; then
            echo "Rolling back to the previous container"
            docker rm -f "$APP_NAME" >/dev/null 2>&1 || true
            docker rename "$APP_NAME-previous" "$APP_NAME"
            docker start "$APP_NAME"
        else
            echo "No previous container was set aside, so nothing to roll back to"
        fi
    '''
}

pipeline {
    agent any

    parameters {
        string(name: 'BRANCH', defaultValue: 'main',
                description: 'Branch to build (ignored by a multibranch job)')
        booleanParam(name: 'DEPLOY', defaultValue: true,
                description: 'Deploy a main build to Docker (dind) after the tests pass')
        string(name: 'HOST_PORT', defaultValue: '8086',
                description: 'Port the app is published on, on the dind daemon')
        // The app answers only localhost and these Host names (DNS rebinding, PRD-14). `docker`
        // is the name Jenkins reaches it by; add any name people browse to it with.
        string(name: 'ALLOWED_HOSTS', defaultValue: 'docker',
                description: 'Host names the deployed app answers besides localhost, comma-separated (PRINTLAB_ALLOWED_HOSTS); must include docker for the smoke test')
    }

    // Checks GitHub for new commits every ~5 minutes. Polling starts after the first build.
    triggers {
        pollSCM('H/5 * * * *')
    }

    environment {
        SCM_URL = 'https://github.com/jiyo4476/print-workflow-lab.git'
        APP_NAME = 'print-workflow-lab'
        // The image's repository on the dind daemon; each build is tagged with its number.
        IMAGE_REPO = 'print-workflow-lab'
        // The deployed app's database: PostgreSQL on the Docker host, outside dind. Its user and
        // password are the Jenkins credential 'printlab-db'.
        DB_HOST = 'host.docker.internal'
        DB_URL = 'jdbc:postgresql://host.docker.internal:5433/pwl'
        // The dind sidecar's name on the Jenkins network; deployed ports are published there.
        DEPLOY_HOST = 'docker'
        // Jenkins' console doesn't render ANSI colours.
        NO_COLOR = '1'
        // Maven and npm caches live in .cache/ in the workspace. Clean-up skips that folder, so
        // later builds don't download everything again. The build containers run as Jenkins'
        // user (1000:1000), which owns the workspace but can't write to the image's home folder.
        MAVEN_USER_HOME = "${WORKSPACE}/.cache/maven"
        npm_config_cache = "${WORKSPACE}/.cache/npm"
        // PRD-13: a throwaway PostgreSQL on its own network, for the repository tests. Branches
        // and pull requests build at the same time, so each executor has its own names.
        PG_CONTAINER = "pwl-postgres-test-${env.EXECUTOR_NUMBER}"
        PG_NETWORK = "pwl-postgres-test-${env.EXECUTOR_NUMBER}"
        PG_IMAGE = 'postgres:17-alpine@sha256:742f40ea20b9ff2ff31db5458d127452988a2164df9e17441e191f3b72252193'
    }

    options {
        buildDiscarder(logRotator(numToKeepStr: '20'))
        timeout(time: 30, unit: 'MINUTES')
        // Per branch. Queue a second build rather than abort the first: aborting
        // mid-deploy could leave the app stopped with no rollback.
        disableConcurrentBuilds()
        skipDefaultCheckout(true)
        timestamps()
    }

    stages {
        stage('Checkout') {
            steps {
                sh 'find . -mindepth 1 -maxdepth 1 ! -name .cache -exec rm -rf {} +'
                script {
                    if (env.BRANCH_NAME) {
                        checkout scm
                    } else {
                        git url: env.SCM_URL, branch: params.BRANCH
                    }
                }
                sh 'test -x mvnw && test -f package-lock.json'
            }
        }

        stage('Java build and tests') {
            agent {
                docker {
                    image 'eclipse-temurin:21.0.13_9-jdk-noble@sha256:bc12ebd88ffa6dda0092940e179365b05aef8d813b867f9df5a1f168c9a44feb'
                    reuseNode true
                }
            }
            steps {
                // verify = compile, unit tests, the WAR, the JaCoCo report and its coverage gate.
                sh './mvnw -B -Dmaven.repo.local="$MAVEN_USER_HOME/repository" verify'
            }
        }

        stage('Start PostgreSQL') {
            steps {
                // The password is random per build and lives in the workspace, which is cleaned up.
                sh '''
                    docker rm -f "$PG_CONTAINER" >/dev/null 2>&1 || true
                    docker network rm "$PG_NETWORK" >/dev/null 2>&1 || true
                    docker network create "$PG_NETWORK" >/dev/null
                    head -c 16 /dev/urandom | od -An -tx1 | tr -d ' \\n' > .pg-password
                    docker run -d --name "$PG_CONTAINER" --network "$PG_NETWORK"                         -e POSTGRES_PASSWORD="$(cat .pg-password)" -e POSTGRES_DB=pwl                         "$PG_IMAGE" >/dev/null
                    for attempt in $(seq 1 30); do
                        # Over TCP inside the container: the server the image starts first, while
                        # it sets up the database, listens only on its socket, so it doesn't count.
                        if docker exec "$PG_CONTAINER" pg_isready -h 127.0.0.1 -U postgres -d pwl                                 >/dev/null 2>&1; then
                            echo "PostgreSQL ready after $attempt attempt(s)"
                            exit 0
                        fi
                        sleep 2
                    done
                    echo "PostgreSQL did not become ready"
                    docker logs --tail 50 "$PG_CONTAINER" || true
                    exit 1
                '''
            }
        }

        stage('PostgreSQL repository tests') {
            agent {
                docker {
                    image 'eclipse-temurin:21.0.13_9-jdk-noble@sha256:bc12ebd88ffa6dda0092940e179365b05aef8d813b867f9df5a1f168c9a44feb'
                    // Joins the network the Start PostgreSQL stage created (PG_NETWORK).
                    args "--network ${env.PG_NETWORK}"
                    reuseNode true
                }
            }
            environment {
                PRINTLAB_TEST_POSTGRES_URL = "jdbc:postgresql://${env.PG_CONTAINER}:5432/pwl"
                PRINTLAB_TEST_POSTGRES_USER = 'postgres'
            }
            steps {
                // Every store and web test (the ones that use TestDatabases, and the rest of those
                // packages, which are quick), now against real PostgreSQL. A whole package, not a
                // list of classes, so a new database test can't be left out. Each test gets its
                // own schema, which the JVM drops when the tests finish; requirePostgres makes a
                // missing URL fail instead of quietly running on H2.
                sh '''
                    export PRINTLAB_TEST_POSTGRES_PASSWORD="$(cat .pg-password)"
                    ./mvnw -B -Dmaven.repo.local="$MAVEN_USER_HOME/repository"                         -Dtest='dev.yjimmy.printlab.store.**.*Test,dev.yjimmy.printlab.web.**.*Test'                         -Dprintlab.test.requirePostgres=true test
                '''
            }
        }

        stage('Dashboard tests') {
            agent {
                docker {
                    image 'node:26.13.1-alpine@sha256:6bd9ab43c0ec0190ca7b2d193906cb8b7edf6e7f4afa43ddeccd6452710bffb5'
                    reuseNode true
                }
            }
            steps {
                sh 'node --version && npm --version'
                sh 'npm ci --ignore-scripts && npm test'
            }
        }

        stage('Build image') {
            steps {
                // Every build builds the image from the repository's Dockerfile (PRD-18, AC-1);
                // .dockerignore keeps the context to the files the build needs. The WAR is built
                // again inside it, without tests, so the image never depends on this workspace's
                // target/. Its Maven cache is a BuildKit cache on the dind daemon.
                // The image is tagged per build (.ci-image) for the Compose smoke test and removed
                // when the build ends; a deploy also tags it with the build number and latest.
                sh '''
                    tag=$(printf 'ci-%s' "$BUILD_TAG" | tr 'A-Z' 'a-z' | tr -c 'a-z0-9_.\\n-' '-' | cut -c1-120)
                    echo "$IMAGE_REPO:$tag" > .ci-image
                    docker build \
                        --label org.opencontainers.image.source="$SCM_URL" \
                        --label org.opencontainers.image.revision="$(git rev-parse HEAD)" \
                        -t "$(cat .ci-image)" .
                '''
                script {
                    if (deploys()) {
                        sh '''
                            docker tag "$(cat .ci-image)" "$IMAGE_REPO:$BUILD_NUMBER"
                            docker tag "$(cat .ci-image)" "$IMAGE_REPO:latest"
                        '''
                    }
                }
            }
        }

        stage('Compose smoke test') {
            environment {
                // On the dind daemon, apart from the deployed app's HOST_PORT and from builds on
                // other executors. The data folder is in the workspace, which dind can also see.
                SMOKE_HOST = "${env.DEPLOY_HOST}"
                SMOKE_PROJECT = "pwl-smoke-${env.EXECUTOR_NUMBER}"
                SMOKE_BUILD = '0'
                SMOKE_TIMEOUT = '120'
            }
            steps {
                // docker/compose-smoke.sh: docker compose up, wait for /api/health, generate a PDF
                // and an AFP run with `printlab` in the app container, wait until both jobs are
                // COMPLETE, then docker compose down -v. It cleans up after itself on failure.
                sh '''
                    docker compose version
                    export PRINTLAB_IMAGE="$(cat .ci-image)"
                    export PRINTLAB_PORT=$((18080 + EXECUTOR_NUMBER))
                    export TMPDIR="$WORKSPACE/.smoke"
                    mkdir -p "$TMPDIR"
                    sh docker/compose-smoke.sh
                '''
            }
        }

        stage('Deploy') {
            when { expression { deploys() } }
            environment {
                // The build that first adds the parameter may not have it yet.
                PRINTLAB_ALLOWED_HOSTS = "${params.ALLOWED_HOSTS ?: env.DEPLOY_HOST}"
            }
            steps {
                script {
                    // If the new container can't start, the old one must come back up.
                    try {
                        withCredentials([usernamePassword(credentialsId: 'printlab-db',
                                usernameVariable: 'PRINTLAB_DB_USER',
                                passwordVariable: 'PRINTLAB_DB_PASSWORD')]) {
                            // Containers on dind can't resolve the Docker host's name, so look it
                            // up here and pass the address in. `-e NAME` with no value takes it
                            // from this shell, which keeps the login out of the command line.
                            // The old container is stopped and kept until the smoke test passes.
                            sh '''
                                db_ip=$(getent ahostsv4 "$DB_HOST" | awk 'NR==1 {print $1}')
                                if [ -z "$db_ip" ]; then
                                    echo "Cannot resolve $DB_HOST"
                                    exit 1
                                fi
                                if docker container inspect "$APP_NAME" >/dev/null 2>&1; then
                                    docker rm -f "$APP_NAME-previous" >/dev/null 2>&1 || true
                                    docker stop "$APP_NAME" >/dev/null
                                    docker rename "$APP_NAME" "$APP_NAME-previous"
                                fi
                                docker run -d --name "$APP_NAME" --restart unless-stopped \
                                    -p "$HOST_PORT:8080" \
                                    --add-host "$DB_HOST:$db_ip" \
                                    -e PRINTLAB_DB_URL="$DB_URL" \
                                    -e PRINTLAB_DB_USER -e PRINTLAB_DB_PASSWORD \
                                    -e PRINTLAB_ALLOWED_HOSTS \
                                    "$IMAGE_REPO:$BUILD_NUMBER"
                            '''
                        }
                    } catch (err) {
                        rollbackToPrevious()
                        throw err
                    }
                }
            }
        }

        stage('Smoke test') {
            when { expression { deploys() } }
            steps {
                // Tomcat needs a few seconds to unpack and start the WAR.
                sh '''
                    url="http://$DEPLOY_HOST:$HOST_PORT/api/health"
                    for attempt in $(seq 1 30); do
                        if curl -fs "$url" | tee .health.json | grep -q '"status":"UP"'; then
                            echo "Healthy after $attempt attempt(s): $(cat .health.json)"
                            exit 0
                        fi
                        sleep 2
                    done
                    echo "No healthy response from $url after 60 s"
                    exit 1
                '''
            }
            post {
                failure {
                    // Show why it failed, then put the previous version back.
                    sh 'docker logs --tail 100 "$APP_NAME" || true'
                    script { rollbackToPrevious() }
                }
                success {
                    // Keep the five newest numbered images, and never the one that's running.
                    sh '''
                        docker rm -f "$APP_NAME-previous" >/dev/null 2>&1 || true
                        running=$(docker inspect -f '{{.Config.Image}}' "$APP_NAME")
                        docker images "$IMAGE_REPO" --format '{{.Tag}}' | grep -E '^[0-9]+$' \
                            | sort -n | head -n -5 \
                            | while read -r tag; do
                                if [ "$IMAGE_REPO:$tag" != "$running" ]; then
                                    docker rmi "$IMAGE_REPO:$tag" >/dev/null || true
                                fi
                            done
                        docker image prune -f >/dev/null
                        echo "Images kept: $(docker images "$IMAGE_REPO" --format '{{.Tag}}' | sort -n | tr '\\n' ' ')"
                    '''
                }
            }
        }
    }

    post {
        always {
            junit testResults: 'target/surefire-reports/*.xml', allowEmptyResults: true
            archiveArtifacts artifacts: 'target/site/jacoco/**', allowEmptyArchive: true
            sh '''
                docker rm -f "$PG_CONTAINER" >/dev/null 2>&1 || true
                docker network rm "$PG_NETWORK" >/dev/null 2>&1 || true
                # The per-build image tag. A deployed image keeps its numbered tag; any other
                # build's image goes, and its layers stay in the build cache.
                if [ -f .ci-image ]; then
                    docker rmi "$(cat .ci-image)" >/dev/null 2>&1 || true
                fi
            '''
        }
        success {
            // The project builds a WAR, not a JAR.
            archiveArtifacts artifacts: 'target/*.war', fingerprint: true
            echo(deploys()
                    ? "Deployed ${env.IMAGE_REPO}:${env.BUILD_NUMBER}: http://${env.DEPLOY_HOST}:${params.HOST_PORT}/"
                    : 'Tests passed; not deployed (not main, or DEPLOY is off)')
        }
        cleanup {
            sh 'find . -mindepth 1 -maxdepth 1 ! -name .cache -exec rm -rf {} +'
        }
    }
}
