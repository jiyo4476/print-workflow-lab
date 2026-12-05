# Continuous integration

Jenkins is the project's only CI. The pipeline is defined in [`Jenkinsfile`](../Jenkinsfile) and
runs on a Jenkins controller that is **not** part of this repository. Jenkins runs in Docker, and builds run in pinned
containers on a `docker:dind` sidecar that Jenkins reaches over TLS at `tcp://docker:2376`.

## What a build does

1. **Checkout:** clones the branch or pull request being built (in a plain pipeline job, `main`
   or the `BRANCH` parameter).
2. **Java build and tests:** `./mvnw verify` (compile, unit tests, WAR, JaCoCo gate) in
   `eclipse-temurin:21.0.13_9-jdk-noble`.
3. **Start PostgreSQL:** starts a throwaway `postgres:17-alpine` on its own network on the dind
   daemon, with a random password per build, and waits until it accepts connections.
4. **PostgreSQL repository tests:** runs every test in the `store` and `web` packages (the
   persistence tests of PRD-13 and the API tests that save through them) against that database
   in the JDK image, joined to the network. Each test gets its own schema, dropped when the tests
   finish. `-Dprintlab.test.requirePostgres=true` makes a missing database URL fail the stage
   instead of letting the tests run on H2. The container and network are removed after every
   build.
5. **Dashboard tests:** `npm ci --ignore-scripts && npm test` in `node:26.13.1-alpine`.
6. **Build image:** builds the repository's `Dockerfile` (PRD-18) on the dind daemon, tagged for
   this build only. It is removed when the build ends, unless it was deployed.
7. **Compose smoke test:** runs [`docker/compose-smoke.sh`](../docker/compose-smoke.sh) with that
   image: `docker compose up` (app and PostgreSQL) on port `18080 + EXECUTOR_NUMBER` of the dind
   daemon, waits for `/api/health`, generates a PDF run and an AFP run with `printlab` in the app
   container, and waits until both jobs are `COMPLETE`. The stack, its database and its data
   folder (`.smoke/` in the workspace) are removed afterwards, pass or fail.
8. **Deploy, Smoke test** (`main` only, when `DEPLOY` is on): runs the image on the dind daemon at
   `HOST_PORT` with the [database settings](#the-apps-database), and waits for `/api/health` to
   report `UP`. The old container is stopped and kept until then; a failed deploy or smoke test
   starts it again, with the settings it had.

Test results are published with JUnit. The JaCoCo report and the WAR are archived.

## Required Jenkins setup

Jenkins LTS (JDK 21) with these plugins:

- Pipeline (`workflow-aggregator`)
- Git
- GitHub Branch Source (`github-branch-source`)
- Docker Pipeline (`docker-workflow`)
- Credentials Binding (`credentials-binding`)
- JUnit
- Timestamper

Tested with the plugin set above, apart from GitHub Branch Source and the multibranch job, which
haven't been tried yet. Jenkins LTS with JDK 21; other versions may work.

The Jenkins service needs `DOCKER_HOST=tcp://docker:2376`, `DOCKER_TLS_VERIFY=1` and
`DOCKER_CERT_PATH` pointing at the client certificates. The dind container must be able to
run privileged.

The Jenkins image needs the Docker CLI with the Buildx and Compose v2 plugins (`docker buildx`,
`docker compose`; Docker's `docker-buildx-plugin` and `docker-compose-plugin` packages): the
Dockerfile uses BuildKit features, and the Compose smoke test runs `docker compose`. The dind
container must see the Jenkins home at the same path as Jenkins does (the usual shared volume),
because Compose bind-mounts folders from the workspace.

## Creating the job

1. Add the `github-status` credential (see [Credentials](#credentials)).
2. New Item > **Multibranch Pipeline** > name it `print-workflow-lab`. Delete or disable an older
   single-branch job first, so two jobs don't deploy the same app.
3. **Branch Sources** > **GitHub**. Credentials: `github-status`. Repository URL:
   `https://github.com/jiyo4476/print-workflow-lab`.
4. Behaviours: discover branches (excluding those that are also pull requests) and pull requests
   **from origin**. Remove pull requests from forks: a build runs the pull request's own
   `Jenkinsfile` with access to the privileged Docker sidecar.
5. Script Path: `Jenkinsfile`.
6. **Scan Multibranch Pipeline Triggers:** periodically, every 5 minutes. Jenkins isn't exposed
   to the internet, so GitHub can't send it webhooks.

Jenkins then posts each build's result on the commit as
`continuous-integration/jenkins/pr-merge` or `.../branch`, which is the check a pull request
shows. Nothing builds while the Jenkins machine is off.

## Credentials

The repository contains no credentials. Secrets go in the Jenkins credential store and are read
with `withCredentials`. Never put one in `Jenkinsfile` or any file in this repository.

| ID | Kind | Holds | Used by |
|---|---|---|---|
| `github-status` | Username with password | The GitHub user, and a fine-grained token for this repository with read access to contents and pull requests and read/write access to commit statuses | Scanning the repository and posting results |
| `printlab-db` | Username with password | The deployed app's PostgreSQL user and password | The Deploy stage on `main` |

Without `printlab-db` the Deploy stage fails and the running app is left as it is.

## The app's database

The Deploy stage starts the app with `PRINTLAB_DB_URL` (`DB_URL` in `Jenkinsfile`),
`PRINTLAB_DB_USER` and `PRINTLAB_DB_PASSWORD`. The default URL is a database named `pwl` on
port 5433 of the machine running Docker (`host.docker.internal`). Before the first deploy:

1. Create the database and a user that owns it. The app creates its tables when it starts.
2. Add the `printlab-db` credential in **Manage Jenkins > Credentials**.

If PostgreSQL refuses the connection, the app doesn't start and the build rolls back. A
`no pg_hba.conf entry` line in the app's log names the address that needs a rule. Anyone with
access to the dind daemon can read the password with `docker inspect`.

The deployed container has no `config/input-devices.yaml`, so it watches no hot folders and
runs no jobs. The job list shows what is already in the database; retry and reprint answer 503.

## Parameters

| Name | Default | Meaning |
|---|---|---|
| `BRANCH` | `main` | Branch to build in a plain pipeline job; a multibranch job ignores it |
| `DEPLOY` | `true` | On `main`: build the image, deploy it, and smoke-test it |
| `HOST_PORT` | `8086` | Port on the dind daemon the app is published on |
| `ALLOWED_HOSTS` | `docker` | Host names the deployed app answers besides `localhost`, comma-separated; passed as `PRINTLAB_ALLOWED_HOSTS` |

The app is reachable from Jenkins at `http://docker:<HOST_PORT>/`. dind publishes no ports
to the host.

The app answers only requests whose `Host` is `localhost`, `127.0.0.1`, `[::1]` or a name in
`PRINTLAB_ALLOWED_HOSTS` (ports ignored); anything else gets 421 (PRD-14, DNS rebinding). The
deploy's smoke test calls it as `docker`, so `ALLOWED_HOSTS` must keep `docker`. If you reach the
deployed app by another name (a reverse proxy, a LAN name), add that name too, for example
`docker,printlab.lan`. The Compose smoke test passes its own `SMOKE_HOST` the same way.

## Keeping versions in step

The JDK, Node and Tomcat versions are pinned by tag and digest in `Jenkinsfile`. Update them
together with `pom.xml`, in one PR.
