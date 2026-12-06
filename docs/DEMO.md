# Five-minute Print Workflow Lab demo

Everything runs in Docker: Tomcat with the app, and PostgreSQL. The host needs only Docker with
Compose v2, and no JDK, Maven or Node. Every command below is the same in PowerShell, bash and
zsh. Run them from the repository root.

## 1. Start the stack (before the demo)

```
docker compose up -d --build
docker compose ps
```

The first build downloads Maven's dependencies and takes a few minutes. Wait until `app` shows
`healthy`, then open [http://localhost:8080/](http://localhost:8080/).

**Port 8080 taken?** Set `PRINTLAB_PORT` in a `.env` file next to `docker-compose.yml`, for
example `PRINTLAB_PORT=8095` (see `.env.example`), and run `docker compose up -d` again. Use
that port in every URL below.

**Showing it from another computer?** The app has no login, so Compose publishes it on
`127.0.0.1` only. `PRINTLAB_BIND=0.0.0.0` in `.env` opens it to the network; do that only on a
network you trust.
**On Linux**, the app runs as uid 1000, not root. Create its folders first, as yourself, so Docker
doesn't create them as root: `mkdir -p hotfolder work output error`. If your uid isn't 1000, also
put `PRINTLAB_UID` and `PRINTLAB_GID` (from `id -u` and `id -g`) in `.env`. Docker Desktop on
Windows and macOS needs neither.

What Compose sets up:

- The app reads the repository's `config/input-devices.yaml` and `workflows/` (read-only). It
  watches three hot folders: `hotfolder/pdf` (`*.pdf`), `hotfolder/afp` (`*.afp`) and
  `hotfolder/afp-legacy` (AFP with legacy TLE names).
- `hotfolder/`, `work/`, `output/` and `error/` are folders in the repository root, so you can
  open a job's output on the host. Jobs are stored in PostgreSQL.
- To change the input devices or a workflow, edit the file and run `docker compose restart app`.
  No rebuild is needed.

## 2. Prepare the inputs (before the demo)

`printlab` runs the app's command-line tools inside the container. Generate a 50-statement PDF
run with 5 bad addresses, the same run as AFP, and a small run for the retry case. Seed 42 makes
them the same every time.

```
docker compose exec app printlab generate 50 /tmp/demo.pdf 5 42
docker compose exec app printlab generate-afp 50 /tmp/demo.afp 5 42
docker compose exec app printlab generate 3 /tmp/retry.pdf 0 42
```

Stage the failed job that the retry step needs. Its job ticket has a line that isn't
`name=value`, so the first step fails. The ticket goes in first, and then the input it belongs to:

```
docker compose exec app sh -c "echo 'incomplete ticket line' > /data/hotfolder/pdf/retry.pdf.jobprops && mv /tmp/retry.pdf /data/hotfolder/pdf/"
```

Within a few seconds, Jobs shows it as `ERROR`. Note its job ID.

## 3. Present

| Time | Show | Expected result |
|---|---|---|
| 0:00–0:40 | Start on Jobs. A billing run holds many customers' statements, and the workflow has to split, index, route and keep each one. | The API badge is up, and the prepared retry job is in `ERROR`. |
| 0:40–1:40 | Drop the PDF run into its hot folder (command A). Open its job and walk through the phases: split and index, route, presort, output. | The job reaches `COMPLETE` with 50 documents, 5 of them in the `exceptions` queue. `output/<jobId>/` has a folder per queue (`standard/`, `exceptions/`) and a `documents.csv`. |
| 1:40–2:20 | Open Exceptions and show one invalid ZIP. Go back to the job and copy an account number from a document in the standard queue. | Each bad address is an exception on its own document; the rest of the run went through. |
| 2:20–3:30 | Search for the account, select the document from this job, and Reprint it. Follow the child job and open its output. | The child job names its parent, holds the selected document, and completes. Every page of its output carries a REPRINT mark. |
| 3:30–4:15 | Open the source document's Structure view: the index comes from text read in page regions. Then drop the AFP run (command B), search the same account again, and open the AFP document's Structure view. | The PDF view shows the page and its operators. The AFP run indexes the same 50 statements to the same accounts and queues, so the search now finds the account in both runs and the reprint. The AFP view shows the page group (`BNG`), its `TLE`s and the page. |
| 4:15–5:00 | Open the `ERROR` job. Repair its ticket (command C) and click Retry. | The same job ID reaches `COMPLETE`. Its steps show the failed attempt, the retry, and the run that completed, with presort `SKIPPED` because the new ticket says `presort=false`. |

**A**: drop the PDF run:

```
docker compose exec app mv /tmp/demo.pdf /data/hotfolder/pdf/
```

**B**: drop the AFP run:

```
docker compose exec app mv /tmp/demo.afp /data/hotfolder/afp/
```

**C**: repair the ticket. Put the failed job's ID in place of `<jobId>`:

```
docker compose exec app sh -c "echo presort=false > /data/error/<jobId>/retry.pdf.jobprops"
```

Copying a file into `hotfolder/pdf/` or `hotfolder/afp/` on the host works too. The watcher waits
until the file stops growing before it takes it.

## 4. The two AFP reprint marks (extra, about a minute)

AFP reprints can mark their pages in two ways (PRD-21). The demo shows the default first, then
switches the reprint workflow and restarts the app.

1. Reprint a document from the AFP run (`mark: text`, the default). Its Structure view has one
   more `TLE` in the page group, and a second, small presentation text object (`BPT`, `PTX`,
   `EPT`) on each page that holds the REPRINT text. To show the names and values, dump the
   child job's file:

   ```
   docker compose exec app printlab dump-afp /data/output/<childJobId>/standard/00001.afp
   ```

   It shows `Reprint = "<parentJobId>"` among the TLEs.
2. In `workflows/reprint.yaml`, add `mark: overlay` under the `mark-reprint` step's `params`:

   ```yaml
       - name: mark-reprint
         type: MarkReprint
         params:
           text: REPRINT
           mark: overlay
   ```

3. Run `docker compose restart app`, wait for `healthy`, and reprint the same AFP document
   again. Its Structure view (or `dump-afp`) now starts with a resource group holding the
   overlay (`BRG`, `BRS`, `BMO` ... `EMO`), defined once before the document. Each page maps it
   (`MPO`) and includes it (`IPO`) 1 inch in from the top-left corner (`x=1440 y=1440`, in
   1/1440-inch units). Its page has no extra presentation text.
4. Put the workflow back and restart:

   ```
   git checkout -- workflows/reprint.yaml
   docker compose restart app
   ```

A restart doesn't affect jobs or files: they are in PostgreSQL and the host folders. The
generated inputs in the container's `/tmp` are kept too.

## Reset and stop

To start a rehearsal from nothing, empty the job folders and then remove the stack and its
database:

```
docker compose run --rm --no-deps --entrypoint sh app -c "rm -rf /data/hotfolder/* /data/work/* /data/output/* /data/error/*"
docker compose down -v
```

The first command runs in a container because, on Linux, the app's files belong to the
container's user (uid 1000), which may not be you.
`docker compose down` on its own stops the stack and keeps everything for next time.

Rehearse once from a clean clone and once on the machine you will present on, with the account
search, the child job and the retry each time. Keep a short recording and some output samples
ready in case the live demo is interrupted.
