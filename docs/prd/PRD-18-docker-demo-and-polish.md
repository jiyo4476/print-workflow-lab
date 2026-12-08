# PRD-18 — Docker Compose, demo script, README polish

| Plan phase | Size | Depends on | Branch |
|---|---|---|---|
| Presentation | S | 17, 21 | `feature/18-docker-demo` |

## Summary

Make the project start with one command (`docker compose up`: Tomcat plus PostgreSQL), write the
5-minute demo walkthrough, and polish the README, so a hiring manager can see it working from a
clean clone.

## Why

A project that takes an afternoon to set up doesn't get looked at. One command, a scripted demo,
and a README that starts with the ProcessDirector concept map turn the work into something easy
to present and easy to check.

## Users and scenarios

- **Hiring manager / reviewer** clones the repo, runs `docker compose up`, opens
  `http://localhost:8080/`, and follows `docs/DEMO.md`.
- **You, in an interview** run the 5-minute demo from the script without improvising setup.

## Goals

- A multi-stage `Dockerfile`: Maven build stage (`eclipse-temurin:21-jdk`) → runtime
  `tomcat:10.1-jdk21-temurin` with the WAR unpacked as `webapps/ROOT/`.
- `docker-compose.yml` with Tomcat and PostgreSQL, mounted `hotfolder/` and `output/`, and the
  PRD-14 configuration.
- The input devices file and the workflows supplied to the container, so it processes files as
  soon as it starts.
- `docs/DEMO.md`, plus README polish: architecture diagram, demo GIF, updated concept map and
  roadmap.
- An MIT license before making the repository public.
- Image build and Compose smoke test stages in the Jenkins pipeline (PRD-19).

## Non-goals

- Production hardening: TLS, secrets management, resource limits.
- Kubernetes manifests and publishing the image to a registry; those are PRD-20 (k3s on ARM).

## Requirements

**Functional**
- **FR-1** `docker compose up` from a clean clone starts Tomcat and PostgreSQL; the app is
  healthy at `/api/health`.
- **FR-2** No Node stage: the dashboard libraries are already inside the WAR as WebJars.
- **FR-3** `hotfolder/`, `work/`, `output/` and `error/` are bind-mounted under `PRINTLAB_HOME`, so
  files can be dropped in and inspected from the host. Retry and reprint read `work/`, `error/`
  and `output/`, so these must outlive the container, as the database's records of them do.
- **FR-4** `docs/DEMO.md` is step-by-step:
  1. Generate a run with bad addresses.
  2. Drop it in the hot folder.
  3. Watch the job in the dashboard.
  4. Open Exceptions.
  5. Search an account.
  6. Reprint it.
  7. Show the structure view.

  For AFP, it also shows both reprint marks, `mark: text` and `mark: overlay` (PRD-21).
- **FR-5** The README opens with the concept map and a 30-second GIF, then run instructions, an
  architecture diagram and the roadmap.
- **FR-6** A `LICENSE` file (MIT) is added.
- **FR-7** Compose publishes the app on `${PRINTLAB_PORT:-8080}`
  ([Q-09](../OPEN_QUESTIONS.md#q-09--host-port)). `PRINTLAB_PORT` is listed in `.env.example` and
  `docs/DEMO.md`, and the smoke test reads the same variable. The app answers only
  `localhost` and the names in `PRINTLAB_ALLOWED_HOSTS`, which Compose passes through and the
  smoke test sets to its `SMOKE_HOST` (PRD-14 FR-11,
  [Q-25](../OPEN_QUESTIONS.md#q-25--which-host-names-the-app-answers)).
- **FR-8** Compose sets `PRINTLAB_HOME` to `/data` and bind-mounts the repository's `config/` and
  `workflows/` there, read-only. A clean clone therefore watches all three input devices in
  `config/input-devices.yaml` and offers reprint (`workflows/reprint.yaml`).
- **FR-9** A change to the devices file or a workflow takes effect when the app container is
  restarted; the image isn't rebuilt. `docs/DEMO.md` says so.
- **FR-10** The app container includes Java 21 and a `printlab` command that runs the app's
  command-line tools (`generate`, `generate-afp`, `dump-afp` and the rest), so the demo and the
  smoke test need only Docker on the host: no JDK or Maven.

**Non-functional**
- **NFR-1** The image builds reproducibly in CI. Pin base image tags (and digests if practical).
- **NFR-2** The smoke test finishes in under ~3 minutes on CI.
- **NFR-3** Every base image has an `arm64` variant, so PRD-20 can build the same Dockerfile for
  the k3s server. Structure the build stage so it can run on the build machine's platform
  (`FROM --platform=$BUILDPLATFORM`).
- **NFR-4** The app runs as `printlab` (uid and gid 1000), not root
  ([Q-23](../OPEN_QUESTIONS.md#q-23--links-and-special-files-in-hot-folders)). Compose sets
  `user: ${PRINTLAB_UID:-1000}:${PRINTLAB_GID:-1000}` for Linux hosts whose user isn't 1000, and
  the smoke test makes the data folders itself so Docker doesn't make them as root.

## Design notes

- **Java in the image:** the `tomcat:10.1-jdk21-temurin` runtime already carries a JDK 21, so
  nothing more is installed. `printlab` is a small script that runs `dev.yjimmy.printlab.App`
  with the unpacked WAR's `WEB-INF/classes` and `WEB-INF/lib/*` as its class path, for example
  `docker compose exec <app service> printlab generate 50 /data/hotfolder/pdf/run.pdf 5`.
- **Config and workflows are mounted, not built into the image.** Without
  `config/input-devices.yaml` under `PRINTLAB_HOME` the app starts healthy but watches no hot
  folders, so a health check alone doesn't show they arrived. Mounting them keeps one copy, in
  the repository, and lets them be edited without a rebuild. PRD-20 supplies them its own way
  (a `ConfigMap`).
- What the app needs under `PRINTLAB_HOME`:

  | Path | Source | Needed for |
  |---|---|---|
  | `config/input-devices.yaml` | repository, read-only | watching the hot folders |
  | `workflows/statements.yaml` | repository, read-only | the `pdf-statements` device |
  | `workflows/statements-afp.yaml` | repository, read-only | the `afp-statements` device |
  | `workflows/statements-afp-legacy.yaml` | repository, read-only | the `afp-legacy` device |
  | `workflows/reprint.yaml` | repository, read-only | the reprint action |
  | `hotfolder/pdf`, `hotfolder/afp`, `hotfolder/afp-legacy` | host folder | input |
  | `work/`, `output/`, `error/` | host folder | job files, retry and reprint |

  `statements-dpart.yaml` and `statements-preflight.yaml` come along with the folder, but no
  device uses them.
- To show both AFP reprint marks, the demo adds `mark: overlay` to `workflows/reprint.yaml`,
  restarts the app container, and then puts the file back.
- Set the JVM heap in the image (`-XX:MaxRAMPercentage=75` in `CATALINA_OPTS`, so it applies to
  Tomcat and not to `printlab`) and size the container's memory limit to match. The default heap is a quarter of the limit, and the
  PDF splitters are best given about 64 MB + 1.8 KB per object of the input file (README, "Memory
  and large files"); with less they warn, and if the heap runs out the job fails with the heap to
  ask for.
- The image sets Tomcat's `ErrorReportValve` to `showReport="false" showServerInfo="false"`,
  so even the error pages Tomcat writes itself (for requests it refuses before the app sees
  them) don't name its version. The app's own errors never use that page (PRD-14 FR-11).
- The Dockerfile's build stage runs `./mvnw -B -DskipTests package`. Tests run in the normal CI
  job, not in the image build.
- The smoke test script:
  1. `docker compose up -d`
  2. Poll `/api/health` with a timeout.
  3. Use `printlab` in the app container to generate a PDF into `hotfolder/pdf/` and an AFP file
     into `hotfolder/afp/`.
  4. Poll `/api/jobs` until both jobs are `COMPLETE`.
  5. `docker compose down -v`

## Acceptance criteria

| # | Criterion | Verified by |
|---|---|---|
| AC-1 | The image builds in CI | CI image-build job |
| AC-2 | Compose starts healthy and processes a dropped file to `COMPLETE` | CI smoke test |
| AC-3 | A clean clone plus `docs/DEMO.md` works exactly as written | Manual walkthrough, noted in the PR |
| AC-4 | The mounted devices file and workflows are in use, with no setup beyond `docker compose up` | CI smoke test (PDF and AFP jobs); reprint in the manual walkthrough |
| AC-5 | Test input can be generated with only Docker installed | CI smoke test (it uses `printlab`) |

## Test plan

- CI job: build the Docker image.
- CI smoke test: `up -d` → wait for `/api/health` → drop a generated PDF and AFP file → poll
  `/api/jobs` until both are `COMPLETE` → `down`.
- Manual: from a clean clone, follow `docs/DEMO.md` exactly.

## Risks and open questions

Decisions for this PR are tracked in [`docs/OPEN_QUESTIONS.md`](../OPEN_QUESTIONS.md) (Q-09). Record the answers there and here.

- **Decided (Q-09):** port 8080 is often taken on developer machines (it was during the
  scaffold's manual check), so the host port is `${PRINTLAB_PORT:-8080}` (FR-7).
- **Decided (Q-23):** a security review found that a job ticket that was a symbolic link (to
  `/proc/1/environ`) put the container's environment, the database password included, into the
  job's properties on the API, read by Tomcat running as root. Intake now refuses links, the
  ticket step opens its file without following one, and the image runs as uid 1000 (NFR-4).

## Definition of done

- Shared DoD, plus: the repository can be made public (license, no secrets); the
  README roadmap is fully up to date.
