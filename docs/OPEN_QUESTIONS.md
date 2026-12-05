# Open questions

Decisions the PRDs leave to the PR that implements them. When you start a PR, check this file
for its PRD, settle each question in that PR, and record the answer here.

**When a question is answered**

1. Fill in **Answer** and change **Status** to `Decided` (decision made, not built yet) or
   `Answered` (built in a PR). Add the date, and the PR link once there is one.
2. Update the PRD (requirements, design notes and tests) to match the answer.
3. Update `docs/PR_PLAN.md` too if the answer changes a test name or the PR's scope.

Each question lists its options with pros and cons, and a recommendation. The recommendations
are suggestions, not decisions: the PR that answers the question makes the call.

## Summary

| ID | PRD | Question | Recommended | Status |
|---|---|---|---|---|
| [Q-01](#q-01--exception-and-queue-csv-layout) | [PRD-02](prd/PRD-02-routing-rules-and-exception-queue.md) | One CSV per queue, or one CSV with a `queue` column? | One combined CSV | **Decided:** one combined CSV |
| [Q-02](#q-02--real-afp-sample-for-the-manual-check) | [PRD-03](prd/PRD-03-afp-structured-field-reader.md) | Where does a real AFP file for the manual check come from? | Generate one with Apache FOP | **Decided:** AFPWorld sample, local only |
| [Q-03](#q-03--build-the-afp-writer-or-check-in-a-sample) | [PRD-04](prd/PRD-04-afp-test-data-writer.md) | Build the AFP test-data writer, or check in a sample AFP file? | Build the writer; keep the FOP file as a cross-check | Decided |
| [Q-04](#q-04--tle-name-mapping) | [PRD-05](prd/PRD-05-split-afp-step.md) | Add an optional `rename:` map for TLE names? | Not yet; configurable key names only | **Decided:** fully configurable `MapProperties` step |
| [Q-05](#q-05--require-the-postgresql-ci-job) | [PRD-13](prd/PRD-13-persistence.md) | Make the Testcontainers PostgreSQL job required? | Required from the start | **Decided:** required, in Jenkins |
| [Q-06](#q-06--reprint-across-jobs) | [PRD-15](prd/PRD-15-reprint-and-retry.md) | Can one reprint combine documents from different jobs? | Not yet: one job per reprint | **Decided:** one job per reprint; extension noted |
| [Q-07](#q-07--marking-afp-reprints) | [PRD-15](prd/PRD-15-reprint-and-retry.md) | How are reprinted AFP documents marked? | A `Reprint` TLE now; a visible mark later | **Decided:** a text object per page, plus a `Reprint` TLE; overlay later (PR 21) |
| [Q-08](#q-08--exceptions-endpoint) | [PRD-17](prd/PRD-17-dashboard-actions.md) | Reuse document search for the Exceptions view, or add `GET /api/exceptions`? | Add a `queue` filter to the existing documents endpoint | **Decided:** `queue`, `limit`, `offset` on `GET /api/documents` |
| [Q-09](#q-09--host-port) | [PRD-18](prd/PRD-18-docker-demo-and-polish.md) | Which host port does Compose use by default? | `${PRINTLAB_PORT:-8080}` | **Decided:** `${PRINTLAB_PORT:-8080}` |
| [Q-10](#q-10--github-actions-alongside-jenkins) | [PRD-19](prd/PRD-19-jenkins-ci.md) | Keep GitHub Actions alongside Jenkins? | Keep Actions until Jenkins reports status to GitHub | **Decided:** Jenkins only |
| [Q-11](#q-11--docker-access-for-jenkins) | [PRD-19](prd/PRD-19-jenkins-ci.md) | How does Jenkins in Docker get Docker access? | Docker-in-Docker sidecar | **Decided:** Docker or k3s |
| [Q-12](#q-12--building-arm-images) | [PRD-20](prd/PRD-20-k3s-deployment-on-arm.md) | How are arm64 images built? | `buildx` cross-build, Maven stage on the build platform | **Decided:** cross-build |
| [Q-13](#q-13--image-registry-for-k3s) | [PRD-20](prd/PRD-20-k3s-deployment-on-arm.md) | Where are images pushed for k3s to pull? | A registry on the LAN | **Decided:** `registry.yjimmy.dev` |
| [Q-14](#q-14--postgresql-on-k3s) | [PRD-20](prd/PRD-20-k3s-deployment-on-arm.md) | Where does PostgreSQL run for the k3s deployment? | A StatefulSet in the cluster | **Decided:** in the cluster |
| [Q-15](#q-15--manifest-format-and-deploy-trigger) | [PRD-20](prd/PRD-20-k3s-deployment-on-arm.md) | Manifest format, and what triggers a deploy? | Kustomize; auto-deploy `main` | **Decided:** Kustomize; deploy green `main` |
| [Q-16](#q-16--getting-files-into-the-hot-folder-on-k3s) | [PRD-20](prd/PRD-20-k3s-deployment-on-arm.md) | How do files reach the hot folder on the server? | A host folder shared over SMB | **Decided:** SMB share mounted into the pod |
| [Q-17](#q-17--how-jenkins-reaches-the-local-docker) | [PRD-19](prd/PRD-19-jenkins-ci.md) | How does Jenkins reach its local Docker? | Docker-in-Docker sidecar | **Decided:** Jenkins in Docker with a dind sidecar |
| [Q-18](#q-18--draw-the-barcode-as-an-image-or-as-vector-shapes) | [PRD-12](prd/PRD-12-barcode-step.md) | Draw the barcode as an image or as vector shapes? | Vector shapes | **Decided:** vector |
| [Q-19](#q-19--where-in-the-workflow-does-addbarcode-run) | [PRD-12](prd/PRD-12-barcode-step.md) | Where in the workflow does `AddBarcode` run? | `print` phase, before `write-output` | **Decided:** `print`, before `write-output` |
| [Q-20](#q-20--what-does-sequence-mean) | [PRD-12](prd/PRD-12-barcode-step.md) | What does `${sequence}` mean? | Mailing order, renumbered after presort | **Decided:** mailing order; amended: barcodes after routing use `${queuePosition}` |
| [Q-21](#q-21--what-units-do-the-barcode-position-and-size-use) | [PRD-12](prd/PRD-12-barcode-step.md) | What units do the barcode position and size use? | Points, from the top-left | **Decided:** points |
| [Q-22](#q-22--formulas-in-documentscsv) | [PRD-02](prd/PRD-02-routing-rules-and-exception-queue.md) | How does `documents.csv` stop a spreadsheet running values as formulas? | Prefix `'` and quote; leave plain numbers alone | **Answered:** prefix and quote, always on |
| [Q-23](#q-23--links-and-special-files-in-hot-folders) | [PRD-06](prd/PRD-06-multiple-input-devices.md), [PRD-18](prd/PRD-18-docker-demo-and-polish.md) | What happens to a symbolic link in a hot folder, and who does the container run as? | Refuse links; run as non-root | **Answered:** refused at intake and in the ticket step; image runs as uid 1000 |
| [Q-24](#q-24--property-names-the-app-sets-itself) | [PRD-15](prd/PRD-15-reprint-and-retry.md), [PRD-06](prd/PRD-06-multiple-input-devices.md) | Can a file or a ticket set a property the app sets itself? | No: reserve them | **Answered:** reprint drops `reprintMarked`; tickets can't set app-set job properties; splitter names a follow-up |
| [Q-25](#q-25--which-host-names-the-app-answers) | [PRD-14](prd/PRD-14-rest-api-on-tomcat.md), [PRD-17](prd/PRD-17-dashboard-actions.md) | Which `Host` names does the app answer? | An allow-list in a filter | **Answered:** loopback names plus `PRINTLAB_ALLOWED_HOSTS`; 421 otherwise; anti-framing headers |
| [Q-26](#q-26--bounding-structure-requests) | [PRD-14](prd/PRD-14-rest-api-on-tomcat.md) | How is the work of a structure request bounded? | A limit on parses at once, then a deadline | **Answered:** two at once, 503 beyond; no deadline yet |

## PRD-02 — Routing rules and exception queue

### Q-01 — Exception and queue CSV layout

**Question:** does a job write one CSV per queue (`standard.csv`, `exceptions.csv`, …), or one
`documents.csv` with a `queue` column?

| Option | Pros | Cons |
|---|---|---|
| **A. One CSV per queue** | Matches production: each inserter line or exception desk gets only its own manifest. Each file's rows line up with that queue's print file. | The same columns are written several times. Readers (dashboard, PRD-13 import, tests) must find and merge several files. A queue with no documents needs a rule: empty file or no file. |
| **B. One combined CSV with a `queue` column** | One file to read, test and import. Matches the database shape PRD-13 will use. Moving a document between queues is just a value change. | Downstream equipment has to filter by queue. Mixes exception rows with good ones in one place. |
| **C. Both: combined, plus per-queue files derived from it** | Serves both readers. | Two outputs to keep consistent and test. More output files than the demo needs. |

**Recommendation:** B. The per-queue print files already separate the physical output, so the
manifest doesn't need to. Add C later only if a scenario needs per-queue manifests.

**Affects:** PRD-02's job summary requirement and CSV tests; what PRD-13, PRD-14 and PRD-16
read.

- **Answer:** B. One `output/<jobId>/documents.csv` per job, with a `queue` column on every row.
  PRD-02 FR-8 and the new test `documentsCsvListsEveryDocumentWithItsQueue` reflect this.
- **Status:** Decided (2026-11-09) · **PR:** plan PR 2 (`feature/02-routing-rules`)

### Q-22 — Formulas in `documents.csv`

**Question:** `documents.csv` holds values read from the customer's print file (PDF text, AFP
TLEs, DPM entries), and its column names can come from the file too (TLE names). An operator
opens it in Excel or LibreOffice, where a field starting with `=`, `+`, `-` or `@` runs as a
formula (`=HYPERLINK(...)`). How is that stopped, and what about negative numbers, which also
start with `-`?

| Option | Pros | Cons |
|---|---|---|
| **A. Leave values as they are** | The CSV is exactly the index. | A print file can put a live formula in front of an operator (CSV injection). |
| **B. Prefix `'` and quote every field starting with `=`, `+`, `-`, `@`, tab or CR (OWASP)** | Spreadsheets show the text. Simple rule. | `-12.50` becomes `'-12.50`, text rather than a number. Consumers that parse the CSV see the `'`. |
| **C. B, but leave plain numbers (`[+-]?digits[.digits]`) alone** | Amounts stay numbers; a plain number can't be a formula. | One more rule to explain. `-1e5` and `-1+2` are still prefixed. |
| **D. B or C behind a param (`csvFormulaSafe`)** | Raw values for machine consumers. | A switch that's easy to turn off and forget. |

**Recommendation:** C, always on.

- **Answer:** C, always on (no param). A value or column name starting with `=`, `+`, `-`, `@`,
  tab or CR is written as `"'<value>"`, unless it is a plain decimal number such as `-12.50` or
  `+3`. The value in the job's document properties (and the database) is unchanged; only the CSV
  carries the `'`.
- **Status:** Answered (2026-12-05) · **PR:** review fix (`fix/doc-steps-review`), plan PR 2's
  `WriteOutput`

## PRD-03 — AFP structured field reader

### Q-02 — Real AFP sample for the manual check

**Question:** the reader's manual check should run against AFP that this project didn't write.
Where does that file come from?

| Option | Pros | Cons |
|---|---|---|
| **A. A public sample file found online** | Truly independent: written by a real production tool. | Licensing is often unclear, so it may not be safe to check in. Hard to find one with page groups and TLEs. |
| **B. Only PRD-04's own writer output** | No extra tools or licensing. | The reader is checked only against our own writer, so a misunderstanding of the spec shared by both goes unnoticed. |
| **C. Generate one with Apache FOP's AFP output** | Apache-licensed, so the output can be checked in. Independent of our code. FOP has AFP extensions for TLEs, so page-level metadata can be included. | Adds a one-off tool step (FOP isn't a build dependency). Need to confirm the output has the page groups PRD-05 relies on. |

**Recommendation:** C. Check the generated file and its XSL-FO source into
`src/test/resources/afp/`, and note in the PR how it was made. Fall back to B if FOP's output
lacks what's needed.

- **Answer:** A, kept local-only. The "Example Healthcare document" from
  [AFPWorld's sample files](https://www.afpworld.com/educate/sample-afp-files.html) (written by
  Timitoo Formatter Fox) lives in the gitignored `samples/afpworld/`, since it has no
  redistribution license. Only our golden dump of it is checked in
  (`afpworld-health-coverage.dump.txt`); `DumpAfpTest` compares against it when the file is
  present and skips otherwise. Checked on 2026-11-18 in Papyrus AFP Viewer 7.7 SP3: one
  document, one page, as in the dump (BPF/BRG/BDT, no page groups), and the viewer's missing
  font errors name the TrueType fonts (`Arial Bold`) the dump shows in the MDR. The sample has
  no page groups or TLEs, so PRD-05's split is still checked only against our own writer; the
  FOP file (option C) stays an option if that needs an independent cross-check.
- **Status:** Decided (2026-11-18) · **PR:** #12 (sample and golden dump)

## PRD-04 — AFP test-data writer

### Q-03 — Build the AFP writer, or check in a sample

**Question:** build the writer, or skip PRD-04 and check a sample AFP file with page groups and
TLEs into the test resources, then test PRD-05 against it?

| Option | Pros | Cons |
|---|---|---|
| **A. Build the writer** | The best way to learn MO:DCA structure, which is what the interview probes. Seeded, varied test data (bad addresses, many sizes). Enables full DPart/AFP parity in PRD-10, and a visible AFP reprint marker in Q-07. | A medium-sized PR. Risk of the writer and reader sharing the same mistake (mitigated by Q-02). |
| **B. Check in a sample file instead** | Fastest: no PRD-04 at all. | One fixed file, so no varied or bad-data cases. PRD-10's `IndexParityTest` drops to region-only. Less AFP depth to talk about. |
| **C. A minimal writer: page groups and TLEs, no text** | Covers what PRD-05 and PRD-10 need for less work. | Pages are blank, so viewers show nothing useful and Q-07's visible marker isn't possible. |

**Recommendation:** A, with the FOP file from Q-02 kept as an independent cross-check. Drop to
C if time is short; B only as a last resort.

**Knock-on:** with B, PRD-10's `IndexParityTest` compares DPart with region only (see PRD-10).

- **Answer:** A, build the writer. Decided 2026-11-17 when starting PR 4; the FOP cross-check
  (Q-02) stays open.
- **Status:** Decided (2026-11-17) · **PR:** plan PR 4 (`feature/04-afp-writer`)

## PRD-05 — Split AFP step

### Q-04 — TLE name mapping

**Question:** TLE names vary between files (`Account Number`, `ACCT_NO`). Add an optional
`rename:` map to the step params (for example `ACCT_NO: accountNumber`)?

| Option | Pros | Cons |
|---|---|---|
| **A. No map: the step reads fixed property names, and the key TLE name is a param** | Smallest change; covers the files we actually have. | Every other TLE keeps its raw name, so properties differ between AFP and PDF sources. |
| **B. A `rename:` map in the split step's params** | Small, explicit, and easy to test. Lets AFP and PDF jobs share property names. | Only the AFP split step gets it, and PDF needs its own solution. Untested config if no sample needs it. |
| **C. A separate, reusable property-mapping step** | Mirrors how ProcessDirector maps input values to document properties; works for both AFP and PDF. | The most work; designing it without a real need risks the wrong shape. |

**Recommendation:** A now. If a real file needs renaming, prefer C over B, since that's the
ProcessDirector concept worth showing.

- **Answer:** C, fully configurable: add renaming as a separate, reusable `MapProperties` step
  with a `rename:` map and an optional `requiredProperties` checked after renaming. Every name
  comes from the workflow YAML; no TLE or property name is hardcoded in `SplitAfp` or
  `MapProperties`. It's built in PR 5, alongside
  `SplitAfp`. To exercise it end to end, `App generate-afp --tle-names legacy` writes
  production-style TLE names (`ACCT_NO`, `CUST_NAME`, `ZIP_CODE`), and
  `workflows/statements-afp-legacy.yaml` maps them back. See PRD-05 FR-8 to FR-10.
- **Status:** Decided (2026-11-18) · **PR:** plan PR 5 (`feature/05-split-afp`)

## PRD-12 — Barcode step for inserter control

### Q-18 — Draw the barcode as an image or as vector shapes?

**Question:** FR-5 says the barcode is an image XObject. The design notes prefer vector. Which one?

| Option | Pros | Cons |
|---|---|---|
| **A. Vector: one filled rectangle per module** | Sharp at any print size. The content-stream test checks `re`/`f`. | More content-stream operators per barcode. Needs the module matrix from ZXing, not just a bitmap. |
| **B. Image: ZXing bitmap drawn with `drawImage`** | Simpler to write. Matches FR-5 as written. | Can blur or alias at small sizes. A 300 dpi render can still show soft edges. |

**Recommendation:** A. Inserter scanners read printed marks, so print sharpness matters more than code size.

- **Answer:** A, vector. FR-5 changes to vector shapes, and AC-4 checks `re`/`f` at the configured
  position.
- **Status:** Decided (2026-11-25) · **PR:** plan PR 12

### Q-19 — Where in the workflow does `AddBarcode` run?

**Question:** `presort` runs in the `prepare` phase, not `print`. Where does `AddBarcode` go so the
barcode matches the final page order?

| Option | Pros | Cons |
|---|---|---|
| **A. `print` phase, before `write-output`** | Runs after presort, so the order is final. Sits beside the output step that uses it. | Runs in a phase where most steps are writes, not stamping. |
| **B. `prepare` phase, right after `presort`** | Same order guarantee. Stamped before the print phase starts. | The barcode step is in a phase with splitting and indexing. |

**Recommendation:** A, since it's the step that prepares the output for the printer.

- **Answer:** A. `AddBarcode` runs in the `print` phase, before `write-output`. It must run after
  `presort`, so the order is final when stamped.
- **Status:** Decided (2026-11-25) · **PR:** plan PR 12

### Q-20 — What does `${sequence}` mean?

**Question:** `SortDocuments` reorders a job's documents by zip, but each document keeps the
`sequence` it got at split time. So `${sequence}` is the split order, not the mailing order.
Which should the barcode carry?

| Option | Pros | Cons |
|---|---|---|
| **A. Mailing order: renumber documents 1..N after presort** | The barcode matches the order the inserter sees. | Presort now changes `sequence`, which also changes `documents.csv` and any test that checks it. |
| **B. Split order: keep the number from the split** | No change to presort or `documents.csv`. | The barcode number won't match the mailing order, which is what an inserter needs. |

**Recommendation:** A, since the number on the mark should match the order the inserter sees.

- **Answer:** A. After presort, documents are renumbered 1..N in their final order, so `${sequence}`
  is the mailing order. This changes the `sequence` column in `documents.csv`, and the PR must
  update the existing tests that check it.
- **Status:** Decided (2026-11-25) · **PR:** plan PR 12
- **Amended (2026-12-05):** this answer didn't consider routing. Each queue is its own print
  file, and `sequence` numbers the whole job, so the `standard` print file's barcodes skipped
  every number presort gave to an exception, and an inserter reads a skipped number as a missing
  piece. `${sequence}` keeps its meaning (the job's mailing order, and the `sequence` column), and
  a new placeholder, `${queuePosition}`, is the document's 1-based place within its own queue in
  output order: the same number as its file (`standard/00003.pdf`) and the `position` column of
  `documents.csv`. Documents with no queue are counted together. `workflows/statements.yaml` now
  encodes `${jobId}|${queue}|${queuePosition}|${page}|${pageCount}|${accountNumber}`. Tested by
  `AddBarcodeStepTest.queuePositionNumbersEachQueueFromOneWithNoGaps` and
  `RoutingWorkflowTest.standardQueueBarcodesRunFromOneWithNoGaps`. **PR:** review fix
  (`fix/doc-steps-review`)

### Q-21 — What units do the barcode position and size use?

**Question:** The `SplitPdf` regions in `workflows/statements.yaml` are in points. Should the
barcode's position and size use points, or inches?

| Option | Pros | Cons |
|---|---|---|
| **A. Points, from the top-left** | Matches the `SplitPdf` regions and PDF's native unit. No conversion. | Less readable for someone writing a barcode margin by hand. |
| **B. Inches** | Easier to read in the workflow file. Matches PR 15's reprint mark. | A conversion step, and a second unit in the same workflow. |

**Recommendation:** A, to match the regions in the same workflow file.

- **Answer:** A. Position and size are in points, from the top-left of the page, like the regions.
- **Status:** Decided (2026-11-25) · **PR:** plan PR 12

## PRD-13 — Persistence

### Q-05 — Require the PostgreSQL CI job

**Question:** make the Testcontainers PostgreSQL job a required CI check, or keep it optional?
H2's PostgreSQL mode differs from real PostgreSQL in edge cases such as `ON CONFLICT`.

| Option | Pros | Cons |
|---|---|---|
| **A. Optional (non-blocking)** | A slow or flaky container start never blocks a merge. | Failures get ignored, and H2/PostgreSQL differences reach `main`, which is exactly what the job exists to catch. |
| **B. Required on every PR** | The database used in Docker (PRD-18) is tested on every change. GitHub's Ubuntu runners include Docker, so it costs about a minute. | Docker is also needed to run it locally; a container pull failure can block a merge. |
| **C. Only PostgreSQL: drop H2 and use Testcontainers for all repository tests** | One database, no dialect gaps, simpler SQL. | Every local test run needs Docker; slower tests. |

**Recommendation:** B. Keep H2 for the fast local loop and make the PostgreSQL job required
from the PR that adds it.

- **Answer:** B, with a change of CI platform. The PostgreSQL tests are a **required** stage, and
  CI/CD runs in **Jenkins, running locally in Docker**, which then deploys to a **k3s server on
  ARM**. H2 stays for the fast local loop. This added two plan items:
  [PRD-19](prd/PRD-19-jenkins-ci.md) (Jenkins CI, landing right after PRD-00 so this stage has
  a home) and [PRD-20](prd/PRD-20-k3s-deployment-on-arm.md) (deploy to k3s). It also raised
  Q-10 to Q-16 below.
- **Status:** Decided (2026-11-09) · **PR:** — (built in plan PRs 19 and 13)

## PRD-15 — Reprint and retry

### Q-06 — Reprint across jobs

**Question:** can one reprint request combine documents from different jobs?

| Option | Pros | Cons |
|---|---|---|
| **A. No: all documents must come from one job; mixed requests are a 400** | Simple model: one parent per child job. Easy API, tests and dashboard navigation. | An operator with damaged documents from several jobs sends several requests. |
| **B. Yes: one child job with several parents** | Matches real use (one inserter jam can damage several jobs' mail) in one action. | The parent link becomes a join table; the job detail view and audit trail show several parents; child properties that came from one parent need a rule. |
| **C. Yes, but split automatically: one child job per source job** | One operator action; each child still has a single parent. | The API returns several child ids, and the dashboard has no single child job to navigate to. |

**Recommendation:** A for this PR, with a clear error message. If cross-job reprint is wanted
later, C keeps the data model unchanged.

**Affects:** the parent link in the data model, and the test
`documentsFromDifferentJobsCanBeReprintedTogether` (rename it to
`documentsFromDifferentJobsAreRejected` under A).

- **Answer:** A, one source job per reprint; a mixed request is a 400 with a message naming the
  jobs involved. The test is `documentsFromDifferentJobsAreRejected`. **Review later:** how to
  extend to cross-job reprints. Option C (split automatically into one child job per source job)
  is the first candidate, since it keeps one parent per job. PRD-15 records this as a follow-up.
- **Status:** Decided (2026-11-18) · **PR:** plan PR 15 (`feature/15-reprint-retry`)

### Q-07 — Marking AFP reprints

**Question:** PDF reprints get a visible "REPRINT" mark on every page. What do AFP reprints get?

| Option | Pros | Cons |
|---|---|---|
| **A. No mark for AFP; the reprint is recorded only in the job history** | No AFP editing at all. | The printed sheet doesn't show it's a reprint, and the AFP and PDF behavior differ. |
| **B. A `Reprint` TLE in each page group** | Cheap with the PRD-04 writer: adds one structured field per document. Machine-readable by inserters and archives, which is how production systems flag reprints. | Not visible on paper. |
| **C. Visible PTOCA text added to each page** | Same visible result as PDF; shows real presentation-text knowledge. | Must insert text into existing pages: positioning units, code page, and preserving existing text objects. The most work and most risk. |
| **D. A page overlay (IPO) referencing an overlay resource** | How production systems usually add marks; the overlay is defined once. | Needs a resource group and overlay definition; more structure to read, write and test than C. |

**Recommendation:** B in this PR. Add C as a follow-up only if the PRD-04 writer already writes
presentation text that can be reused.

**Affects:** the `reprint` workflow, and whether `ReprintWorkflowTest` gets an AFP case
(`reprintedAfpHasReprintTleOnEveryDocument` under B).

- **Answer:** C now, with B's `Reprint` TLE kept for inserters and archives. The reprint step
  adds a separate "REPRINT" text object (`BPT`/`PTX`/`EPT`) to each page, after the page's
  existing objects, so no existing text is edited. It needs shared page-building helpers and a
  streaming rewrite pass; see PRD-15 FR-9 to FR-13. **Later:** D, a page overlay, is planned as
  plan PR 21 ([PRD-21](prd/PRD-21-afp-reprint-overlay.md)). It reuses those helpers, and adds a
  `mark: text | overlay` choice on the reprint step. **PR 21:** D is added as `mark: overlay`, a
  `REPRINT` overlay defined once in the document's resource group and placed on each page with
  `MPO` and `IPO`. `mark: text` stays the default, so existing reprints don't change.
- **Status:** Decided (2026-11-18) · **PR:** plan PR 15 (`feature/15-reprint-retry`); overlay in
  plan PR 21 (`feature/21-afp-reprint-overlay`)

## PRD-17 — Dashboard actions

### Q-08 — Exceptions endpoint

**Question:** should the Exceptions view use
`GET /api/documents?property=queue&value=exceptions`, or a dedicated `GET /api/exceptions`?

| Option | Pros | Cons |
|---|---|---|
| **A. Reuse property search as is** | No new server code. | Only works if `queue` is stored as a document property; if it's a column (likely after PRD-13), the search won't find it. No paging or sorting. |
| **B. A dedicated `GET /api/exceptions`** | Can add exception-specific fields, such as the rule that routed the document. | A second endpoint that mostly repeats search; more tests and more API to maintain. |
| **C. Add `queue`, `limit` and `offset` filters to the existing `GET /api/documents`** | One endpoint serves search and Exceptions; paging helps search too; no special case for `queue`. | Changes PRD-14's endpoint, so its tests and contract fixture grow. |

**Recommendation:** C. Check first whether A already works with the PRD-13 schema; if it does
and paging isn't needed yet, A is fine.

**Affects:** whether `ExceptionsApiTest` exists (under C, its cases move into
`DocumentsApiTest`).

- **Answer:** C. PR 14 builds `GET /api/documents` with `queue`, `limit` and `offset` filters
  from the start, and the Exceptions view calls `GET /api/documents?queue=exceptions`. There is
  no `ExceptionsApiTest`; its cases are in `DocumentsApiTest`.
- **Status:** Decided (2026-11-18) · **PR:** plan PRs 14 and 17

## PRD-18 — Docker demo and polish

### Q-09 — Host port

**Question:** which host port does Compose use by default? Port 8080 was taken (by Docker)
during the scaffold's manual check.

| Option | Pros | Cons |
|---|---|---|
| **A. Fixed 8080** | Tomcat's default; what reviewers expect. | Fails on any machine where 8080 is in use, which is common. |
| **B. Configurable, defaulting to 8080: `${PRINTLAB_PORT:-8080}`** | Works by default and can be changed with one variable. Matches the Maven `tomcat.port` property already used for Cargo. | One more thing to document. |
| **C. Fixed, uncommon port (e.g. 18080)** | Rarely clashes. | Surprising; still fails if taken, and every doc and the smoke test must use it. |

**Recommendation:** B. Mention `PRINTLAB_PORT` in `docs/DEMO.md` and `.env.example`, and have
the smoke test read the same variable.

- **Answer:** B, `${PRINTLAB_PORT:-8080}`, documented in `docs/DEMO.md` and `.env.example`; the
  smoke test reads the same variable.
- **Status:** Decided (2026-11-18) · **PR:** plan PR 18

## PRD-19 — Jenkins CI, running locally in Docker

### Q-10 — GitHub Actions alongside Jenkins

**Question:** the repository already has a GitHub Actions workflow. Once Jenkins runs CI, what
happens to it? A Jenkins on the local machine can't receive GitHub webhooks unless it's exposed,
but it can poll GitHub and post build results back as commit statuses using a token.

| Option | Pros | Cons |
|---|---|---|
| **A. Replace: delete the Actions workflow once Jenkins is green** | One CI system, one set of rules. Matches the "run locally" goal. | PRs only show a status if Jenkins posts it back; when the local machine is off, nothing builds. |
| **B. Keep both permanently** | PRs always get a check, even when Jenkins is off. | Two pipelines to keep in step; they can disagree. |
| **C. Keep Actions for PR checks, use Jenkins for `main` and deployment** | Hosted CI for reviews, local Jenkins for CD. | The PostgreSQL stage needs Docker in both places; split responsibility is harder to explain. |

**Recommendation:** keep Actions while PRD-19 is being built, then A once Jenkins posts commit
statuses to GitHub (GitHub Branch Source plugin with a token). Polling every few minutes avoids
exposing Jenkins.

- **Answer:** A, Jenkins only. GitHub Actions minutes cost money, so PRD-19 deletes `.github/workflows/ci.yml` once the Jenkins pipeline is green. Jenkins polls GitHub (it isn't exposed to the internet) and posts each build's result back as a commit status, so PRs still show a check.
- **Status:** Decided (2026-11-09) · **PR:** — (built in plan PR 19)

### Q-11 — Docker access for Jenkins

**Question:** Jenkins runs in a container but must start containers itself (pipeline agents,
Testcontainers, image builds). How does it reach Docker?

| Option | Pros | Cons |
|---|---|---|
| **A. Mount the host's Docker socket** | Simplest; fastest; images are shared with the host. | Anything in a build gets root-equivalent access to the host. On Windows, Docker Desktop's socket paths and networking need extra care. |
| **B. A Docker-in-Docker (`docker:dind`) sidecar, reached over TLS** | The setup in Jenkins' own Docker install guide. Builds are isolated from the host's containers. | Privileged container; a separate image cache (slower first builds); Testcontainers needs `TESTCONTAINERS_HOST_OVERRIDE`. |
| **C. Jenkins agents as pods in the k3s cluster (Kubernetes plugin)** | Reuses the cluster; no Docker on the Jenkins host. | Builds now depend on the ARM server; image builds need Kaniko or BuildKit; Testcontainers in pods is harder. Contradicts "run locally". |

**Recommendation:** B. It's documented, keeps builds off the host's Docker, and works the same on
Windows and Linux.

- **Answer:** Docker (A or B) plus k3s (C): Jenkins starts containers either on Docker or on the k3s cluster it's connected to (Kubernetes plugin). Testcontainers and image builds stay on Docker, since they need a Docker daemon; other stages can run as pods on k3s. How Jenkins reaches its local Docker (socket mount or Docker-in-Docker) is still open as [Q-17](#q-17--how-jenkins-reaches-the-local-docker).
- **Status:** Decided (2026-11-09) · **PR:** — (built in plan PR 19)

## PRD-20 — Deploy to k3s on ARM

### Q-12 — Building ARM images

**Question:** how does the pipeline produce an image that runs on the ARM server?

| Option | Pros | Cons |
|---|---|---|
| **A. `docker buildx` cross-build on the Jenkins machine; the Maven stage on the build platform** | The WAR doesn't depend on CPU architecture, so only the small runtime layer is arm64 and QEMU emulation barely runs. Can push `amd64` and `arm64` as one multi-arch image, so Compose (PRD-18) keeps working locally. | Needs `buildx` and QEMU binfmt set up in the Docker that Jenkins uses (Q-11). |
| **B. Build natively on the ARM server (a Jenkins agent there)** | No emulation; the image is exactly what runs. | Builds load the server that's also running the app; another agent to maintain. |
| **C. Full QEMU emulation of the whole build** | No Dockerfile changes. | Maven under emulation is very slow (many minutes). |

**Recommendation:** A, with `FROM --platform=$BUILDPLATFORM` on the Maven stage, building
`linux/amd64,linux/arm64`.

- **Answer:** A. Cross-build on the Jenkins machine with `docker buildx`, with the Maven stage on the build platform, producing `linux/amd64` and `linux/arm64`.
- **Status:** Decided (2026-11-09) · **PR:** — (built in plan PR 20)

### Q-13 — Image registry for k3s

**Question:** where does Jenkins push images, and where does k3s pull them from?

| Option | Pros | Cons |
|---|---|---|
| **A. A registry on the LAN (`registry:2`, next to Jenkins or on the server)** | Everything stays local; fast pulls; no external account. | One more service to run. Needs TLS, or k3s `registries.yaml` set to trust a plain-HTTP registry. No off-site copy. |
| **B. GitHub Container Registry (GHCR), private** | Nothing to host; versions kept off-site; works from anywhere. | Images leave the local network; k3s needs an image pull secret; pulls depend on the internet. |
| **C. No registry: `docker save`, copy to the server, `k3s ctr images import`** | No registry at all. | Not how real deployments work; needs SSH from Jenkins to the server; rollbacks need the old image still on the node. |

**Recommendation:** A, matching the local-first choice in Q-05. Configure `registries.yaml` on
k3s and document it in `docs/DEPLOY.md`.

- **Answer:** A registry at `registry.yjimmy.dev`. Images are pushed as `registry.yjimmy.dev/print-workflow-lab:<commit SHA>`. Its login is a Jenkins credential, and k3s gets pull access through `registries.yaml` or an image pull secret.
- **Status:** Decided (2026-11-09) · **PR:** — (built in plan PR 20)

### Q-14 — PostgreSQL on k3s

**Question:** where does the deployed app's database run?

| Option | Pros | Cons |
|---|---|---|
| **A. A single-instance StatefulSet in the cluster, on a `local-path` volume** | Self-contained; the manifests define the whole system; uses k3s's built-in storage. | No backups or failover; data lives on one disk. |
| **B. PostgreSQL installed directly on the server (or a NAS), outside k3s** | Simple to back up with normal tools; survives cluster rebuilds. | Part of the system isn't in the manifests; a manual setup step. |
| **C. An operator such as CloudNativePG** | Backups, failover and upgrades handled; a production-grade pattern. | Heavy for a small ARM board; much more to learn and explain. |

**Recommendation:** A, using the official `postgres` image (it has arm64 variants), with a
`pg_dump` CronJob as a light backup if wanted. Use the same major version as Compose and the
Testcontainers stage.

- **Answer:** A. A single-instance PostgreSQL StatefulSet inside the cluster, on a `local-path` volume, using the same major version as Compose and the Testcontainers stage.
- **Status:** Decided (2026-11-09) · **PR:** — (built in plan PR 20)

### Q-15 — Manifest format and deploy trigger

**Question:** how are the manifests written, and what triggers a deployment?

| Option | Pros | Cons |
|---|---|---|
| **A. Plain YAML with Kustomize; auto-deploy every green `main` build** | Kustomize is built into `kubectl`, so no extra tool. Setting the image tag per deploy is one command. Every merge reaches the server, which is what CD means. | A bad merge reaches the server quickly (mitigated by the smoke test and automatic undo). |
| **B. A Helm chart** | Common in industry; templating and release history. | Heavier than this app needs; another tool in the pipeline. |
| **C. Deploy only on a tag, or after a manual approval step** | Deliberate releases. | Slower feedback; more ceremony for a one-person project. |
| **D. GitOps (Argo CD or Flux in the cluster)** | The cluster pulls the desired state; drift is visible. | Another always-on service on a small board; changes PRD-20's shape. |

**Recommendation:** A. Revisit C if the server is used for interview demos and must stay stable
at specific times.

- **Answer:** A. Plain manifests with Kustomize (`kubectl apply -k`), and every green `main` build deploys.
- **Status:** Decided (2026-11-09) · **PR:** — (built in plan PR 20)

### Q-16 — Getting files into the hot folder on k3s

**Question:** on a laptop, you drop a file into `hotfolder/`. On the k3s server the hot folder is a
volume inside the cluster. How do operators get files into it?

| Option | Pros | Cons |
|---|---|---|
| **A. A host folder on the server, shared over SMB or NFS and mounted into the pod** | Closest to production: print files arrive on a network share. Drag and drop from any machine. | Ties the pod to that node (fine with one node). Share permissions to set up. |
| **B. An upload endpoint (`POST /api/inputs`) and a dashboard button** | Works anywhere the app is reachable; easy to demo. | New API and UI work outside PRD-20's scope; large files over HTTP; not how hot folders work. |
| **C. `kubectl cp` into the pod** | No extra work. | Developer-only; poor for a demo. |

**Recommendation:** A with SMB, since the demo machine runs Windows. The pipeline's smoke test
can still use `kubectl cp` or `kubectl exec` to drop its file.

- **Answer:** A with SMB. A folder on the k3s server is shared with Samba and mounted into the
  app pod as a `hostPath` volume; a `nodeSelector` pins the pod to that node. The pipeline's
  smoke test drops its file with `kubectl cp`, so it doesn't depend on the share.
- **Status:** Decided (2026-11-18) · **PR:** plan PR 20

## PRD-19, continued

### Q-17 — How Jenkins reaches the local Docker

**Question:** Q-11 decided that Jenkins starts containers on Docker or on k3s. For the Docker
side, how does the Jenkins container reach a Docker daemon? This is what Testcontainers and the
`buildx` cross-build (Q-12) use.

| Option | Pros | Cons |
|---|---|---|
| **A. Mount the host's Docker socket** | Simplest and fastest; images and the build cache are shared with the host. | Anything in a build gets root-equivalent access to the host. On Windows, Docker Desktop's socket path and networking need extra care. |
| **B. A Docker-in-Docker (`docker:dind`) sidecar, reached over TLS** | The setup in Jenkins' own Docker install guide. Builds are isolated from the host's containers and work the same on Windows and Linux. | Runs privileged; a separate image cache (slower first builds); Testcontainers needs `TESTCONTAINERS_HOST_OVERRIDE`. |

**Recommendation:** B.

- **Answer:** B. Jenkins runs in Docker, with a privileged `docker:dind` sidecar that it reaches
  at `tcp://docker:2376` over TLS. This setup already runs locally and stays outside this
  repository, as a shared service for all projects (today in `Documents\containers\jenkins`). PR 19 ships
  only the `Jenkinsfile` and `docs/CI.md`, and sets `TESTCONTAINERS_HOST_OVERRIDE=docker` for
  Testcontainers.
- **Status:** Decided (2026-11-18) · **PR:** plan PR 19

## Security review (December 2026)

Questions raised by the end-to-end security review of `main` at `f452c2f` and settled in the
branch that fixes its findings.

### Q-23 — Links and special files in hot folders

**Question:** a hot folder is where less trusted systems drop files. What happens to an input or
a `.jobprops` ticket that is a symbolic link? The review linked a ticket to `/proc/1/environ` in
the Compose stack: the job completed, and `GET /api/jobs` showed the container's environment,
the database password included, as job properties. A link to a file that isn't `name=value`
leaked its first line through the error message instead.

| Option | Pros | Cons |
|---|---|---|
| **A. Follow links, but check the target is inside the work folder (`toRealPath`)** | Allows a link that points at another file in the same folder. | No real use for one; a check on the real path is easy to get wrong (it races with the link changing). |
| **B. Refuse anything that isn't a plain file, judged without following links** | Simple; nothing outside the folder is ever read. Matches how an unmatched file is treated: left alone, logged once. | A site that links files into a hot folder must copy them instead. |

**Recommendation:** B, and run the image as non-root, so a link that gets through anyway reads
less.

- **Answer:** B.
  - `HotFolderWatcher` reads each entry's attributes with `NOFOLLOW_LINKS`. A link (or a
    junction, a device, a pipe) is never handed off: it stays in the folder and is logged once
    while it stays, like an unmatched file. So is an input whose ticket is a link, which waits
    with its ticket rather than going without it (the link would otherwise wait for the next
    input of that name).
  - `JobIntake.claim` refuses a link as input or ticket before moving anything, and checks again
    what arrived in the work folder, so swapping a file for a link between the check and the
    move doesn't get through.
  - `SetJobPropsFromTextFile` opens the ticket with `NOFOLLOW_LINKS` (`O_NOFOLLOW` on Linux) and
    fails the job if it is a link, for a ticket put in the work folder some other way.
  - The image runs as `printlab`, uid and gid 1000 (the base image's `ubuntu` user, renamed). On
    a Linux host the bind-mounted folders must be writable by that uid: create them first, or
    set `PRINTLAB_UID`/`PRINTLAB_GID` for Compose's `user:`. The smoke test creates them.
  - Hard links are not refused: a hard link is the file itself, it can't cross file systems (so
    not to `/proc`), and Linux's `protected_hardlinks` stops a user linking a file they don't
    own. Windows has no portable way to tell one apart.
- **Status:** Answered (2026-12-05) · **PR:** security-review fixes (plan PRs 6, 18)

### Q-24 — Property names the app sets itself

**Question:** property names come from files (AFP TLE names) and from job tickets, and values
from both and from PDF regions and `DPM`. What stops one of them setting a property the app
relies on? The review ran an AFP file with a TLE named `reprintMarked`: the stored document had
`reprintMarked=yes`, its reprint copied it, and `MarkReprint` skipped the document, so the
reprint went out with no mark. A ticket line `parentJobId=<job>` made an ordinary job look like a
reprint (the AFP `Reprint` TLE value, the startup advice), and `outputDir`, `documentCount` and
the like read as app-set values until a later step replaced them.

| Option | Pros | Cons |
|---|---|---|
| **A. Refuse or rename colliding names where values enter (splitters, tickets)** | One rule at the source; every later step can trust the names. | The split steps are being changed on another branch; touching them here would conflict. |
| **B. Don't trust the property where it matters (`ReprintService` drops `reprintMarked`; tickets can't set app-set job properties)** | Small, local, and closes the reproduced paths. | Each consumer has to know; a new app-set name needs adding again. |

**Recommendation:** B now, A as a follow-up.

- **Answer:** B.
  - `ReprintService` copies the originals' properties without `reprintMarked`
    (`MarkReprintStep.MARKED`), so every child document is marked. Reprinting a reprint marks
    it again, which is the safe way round.
  - `SetJobPropsFromTextFileStep.PROTECTED` lists every job property the app sets:
    `inputFileName`, `inputDevice`, `parentJobId`, `outputDir`, `documentCount`, `totalPages`,
    `documentBytes`, `uncoveredPages`. A ticket line for one is ignored, with a warning.
  - A ticket line with a control character (NUL, escape, ...; tab is fine) fails the job with
    its line number, unquoted.
  - **Follow-up:** have `SplitAfp` refuse or rename TLE names that collide with app-set document
    properties (`queue`, `pageCount`, `format`, `indexError`, `preflight`, `preflightIssues`,
    `reprintMarked`), as `SplitPdfByDPart` already does for three of them. Left out here because
    another branch changes `SplitAfpStep`.
- **Status:** Answered (2026-12-05) · **PR:** security-review fixes (plan PRs 6, 15)

### Q-25 — Which host names the app answers

**Question:** `JsonServlet` refuses cross-site POSTs by comparing `Origin` with the request's own
`Host`, and Tomcat's default host answers any `Host`. After a DNS rebind, an attacker's page is
same-origin to the browser: the review got 200 for `GET /api/jobs` with `Host: evil.example`,
and a POST with a matching `Origin` and `Sec-Fetch-Site: same-origin` got past the check. That
works even with the app bound to 127.0.0.1. Separately, nothing stopped the dashboard being
framed, and a framed dashboard's own POSTs are same-origin too (clickjacking).

| Option | Pros | Cons |
|---|---|---|
| **A. Tomcat `<Host>` aliases with a catch-all default host that answers nothing** | No code. | Lives in `server.xml`, outside the WAR: Cargo, the image and any other Tomcat each need it, and tests can't see it. |
| **B. A servlet filter with an allow-list from config** | In the WAR, so every deployment gets it; tested over HTTP; covers static files too. | One more setting to get right per deployment. |

**Recommendation:** B, with the loopback names always allowed so a local run needs no setting.

- **Answer:** B. `SecurityFilter` (`@WebFilter("/*")`) answers only `localhost`, `127.0.0.1`,
  `[::1]` and the names in `PRINTLAB_ALLOWED_HOSTS` (comma-separated, ports and case ignored,
  read through `PrintLabConfig` like the other settings). Anything else gets 421 Misdirected
  Request on every path and method, with a JSON body under `/api`. It also sets
  `X-Frame-Options: DENY`, `Content-Security-Policy: frame-ancestors 'none'` and
  `X-Content-Type-Options: nosniff` on every response. A wider CSP (`default-src 'self'`) is
  left for later: it needs checking against the dashboard in a browser.
  - Compose passes `PRINTLAB_ALLOWED_HOSTS` through (empty by default: browse to localhost); the
    Compose smoke test sets it to its `SMOKE_HOST` (`docker` in Jenkins).
  - The Jenkins deploy takes it from a new `ALLOWED_HOSTS` parameter, default `docker`, the name
    the deploy's smoke test uses (`docs/CI.md`).
  - `/api/health` is checked like everything else. The image's `HEALTHCHECK` calls `localhost`.
    PRD-20's k3s probes send the pod IP as `Host`, so they will need `httpHeaders` with
    `Host: localhost`, or the probe address in the list.
- **Status:** Answered (2026-12-05) · **PR:** security-review fixes (plan PRs 14, 17)

### Q-26 — Bounding structure requests

**Question:** `GET /api/documents/{id}/structure` parses the document's content streams on the
request thread, with no time limit and no limit on concurrent requests. The review made a
1,280-byte input whose structure took 18.9 s (the content-stream parse is quadratic on it; that
is being fixed on its own branch). Anyone who can reach the API could send such requests in
parallel and use up Tomcat's 200 worker threads, stopping the dashboard and the API.

| Option | Pros | Cons |
|---|---|---|
| **A. A limit on parses at once (a semaphore), 503 beyond it** | Small; bounds the threads at risk whatever makes a parse slow. | A slow parse still runs to the end; two hostile requests block structure views for everyone until they finish. |
| **B. A deadline per request, checked in the parser** | Bounds each parse's time. | Needs a budget passed into `ContentStreamParser`, which is being changed on another branch. |
| **C. Both** | Bounds threads and time. | The cost of both. |

**Recommendation:** A now, B once the parser fix lands.

- **Answer:** A. `DocumentsServlet` parses at most two structures at once
  (`MAX_STRUCTURE_PARSES`); a request beyond that gets 503 with `Retry-After: 5` and a JSON
  error at once, without touching the file. The permit is released however the parse ends.
  **Follow-up:** a per-request deadline (B), once `ContentStreamParser`'s quadratic case is fixed.
- **Status:** Answered (2026-12-05) · **PR:** security-review fixes (plan PR 14)
