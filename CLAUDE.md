# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A learning project: a small production-print workflow engine in Java 21 (hot-folder intake with
an optional job ticket → YAML workflows whose steps are grouped into ProcessDirector's six phases
→ split/index (PDF or AFP), route, presort → output + `documents.csv`), packaged as a WAR
for Tomcat 10.1 with a Marionette.js v4 dashboard. Work proceeds through a numbered plan:
`docs/PR_PLAN.md` (order, testing strategy, conventions), one PRD per item in `docs/prd/`, and
undecided design points in `docs/OPEN_QUESTIONS.md`.

## Commands

Use `./mvnw` (or `mvnw.cmd` on Windows); it downloads Maven on first use.

```bash
./mvnw verify                                   # build, Java tests, JaCoCo report + coverage gate
./mvnw test -Dtest=WorkflowEngineTest           # one test class (no coverage gate in `test`)
./mvnw test -Dtest=WorkflowEngineTest#someMethod  # one test method
./mvnw -q exec:java -Dexec.args="generate 200 run.pdf"  # fake 200-statement print run
./mvnw -q exec:java -Dexec.args="generate 50 bad.pdf 5" # ...with 5 bad addresses
./mvnw -q exec:java -Dexec.args="generate-afp 50 run.afp 5 42" # same run as AFP; seed 42
./mvnw -q exec:java -Dexec.args="generate-afp 50 run.afp --framing bdw"  # blocked records, like a mainframe
./mvnw -q exec:java -Dexec.args="generate-afp 50 run.afp --tle-names legacy" # ACCT_NO, ... TLEs
./mvnw -q exec:java                             # start the input devices in config/input-devices.yaml
./mvnw -q exec:java -Dexec.args="run workflows/statements.yaml"  # one device on ./hotfolder
./mvnw package cargo:run                         # WAR on Tomcat at http://localhost:8080/
./mvnw package cargo:run -Dtomcat.port=8095      # ...on http://localhost:8095/ if 8080 is taken

npm ci && npm test                              # dashboard tests (Mocha + jsdom, Node >= 22)
npx mocha --grep marionetteIsVersion4           # one dashboard test; passing a file path still
                                                # runs every spec because .mocharc.json lists them
npx playwright install chromium                 # once: the browser for the end-to-end tests
npm run e2e                                     # Playwright: WAR on Tomcat (port 8095), throwaway
                                                # PostgreSQL in Docker, seeded runs, real Chromium
npm run e2e -- search.spec                      # one spec file (the seed project always runs)
```

CI is Jenkins only (`Jenkinsfile`, setup in `docs/CI.md`): it runs `./mvnw -B verify`, the
`store` and `web` tests on PostgreSQL and `npm ci --ignore-scripts && npm test`, and deploys `main`.
All must be green. Don't add GitHub Actions workflows (Q-10). The Playwright suite
(`src/test/e2e/`, `playwright.config.mjs`) is not in CI: run it before a PR that changes the
dashboard or the API. Its launcher makes a fresh `PRINTLAB_HOME` in `target/e2e/`, never the
real folders, and the specs wait with `expect.poll`/locators, never fixed sleeps. One run per
checkout at a time: `target/e2e.lock` (`support/run-lock.mjs`) is held by Playwright's own
process for the run and records the database container's id, which every clean-up removes;
the lock stays until Docker has removed that container, and a stale lock is taken over only
while holding `target/e2e.lock.takeover`.

**Coverage gate:** `coverage.line.minimum` in `pom.xml` (JaCoCo; `testdata/` and `App` are
excluded). Never lower it to get a change through; add tests. To raise it, set it to the
report's line total rounded *down* to two decimals, in its own commit.

## Architecture

- **`workflow/`** is the core. `WorkflowDefinition` is a record loaded from YAML
  (`workflows/*.yaml`; unknown properties fail). Steps are grouped under `phases:` into the six
  ProcessDirector phases (`Phase`: receive, prepare, assemble, print, insert, complete), which
  must be listed in that order; `steps()` is the flat list with each `StepDefinition.phase()`,
  and the record's constructor rejects steps out of phase order. In code,
  `new StepDefinition(name, type, params)` is in `prepare`; use `.inPhase(...)` for another.
  `Job.phase()` starts at receive, follows the running step, ends at complete (a failed job keeps
  the failed step's phase); `StepRecord`, `job.json` and `error.txt` carry it. `StepRegistry`
  maps a YAML step `type` to a `Function<Map<String,Object>, Step>` factory; built-ins are registered in `withBuiltIns()`.
  `WorkflowEngine(definition, registry, errorDir, clock)` builds **all** steps (and parses their
  `when:` conditions) in its constructor, so bad config fails at startup, then runs them in
  order; a step whose `when:` is false for the job's properties is recorded as `SKIPPED`.
  `StepRegistry.create` prefixes a factory's `IllegalArgumentException` with the step name. It times each step with
  the injected `Clock` into a `StepRecord` on the job and saves the job as the first one starts
  and after each one: by default (`FileJobStore`) it rewrites `work/<jobId>/job.json`
  (`JobSummaryWriter`, atomic temp-file + move); with `PRINTLAB_DB_URL` set, `JdbcJobStore`
  saves to PostgreSQL instead and no `job.json` is written. The
  saved `currentStep` is the step still to finish, never one that already ran (a restart fails the
  job there: `StartupReconciler` with a database, `FileStartupReconciler` reading
  `work/*/job.json` without one, both only while the app holds `WorkRootLock`,
  `work/.printlab.lock`), and the last step's save marks the job complete. The first exception puts the job
  in `ERROR`, records the step as `FAILED`, stops the run, and `ErrorFolder` moves the input to
  `error/<jobId>/` with an `error.txt`. `Job` holds job properties and an ordered, mutable list
  of `Document` records, each with its own property map. Steps communicate only by changing the
  job's documents and properties.
- **`workflow/rules/`** is the rule model shared by `when:` and `RouteDocuments`: a sealed
  `Condition` (`Rule`, `All`, `Any`) built by `RuleParser`, which rejects every config mistake
  and compiles regexes at load time.
- **`steps/`** are the step implementations. Each takes its raw YAML params in the constructor and
  reads them through the package-private `Params` helper, whose errors name the missing param. To
  add a step type: implement `Step`, register it in `StepRegistry.withBuiltIns()`, and use it from YAML.
  `SplitPdfStep` finds document boundaries and properties from text in page regions
  (`[x, y, w, h]` in points from the top-left). The regions in `statements.yaml` match the
  layout `testdata/StatementLayout` describes, so change both together. Its optional
  `newDocumentWhen` (rule syntax, tested against the page's region values) starts a document even
  when `splitOn` repeats; a PDF with no pages fails. `extractor: pdfbox` (default) reads the
  regions with PDFBox's `PDFTextStripperByArea`, `extractor: builtin` with `pdf/RegionTextExtractor`
  (documents are written with PDFBox either way). `SplitAfpStep` is the AFP counterpart: one
  document per top-level BNG/ENG, written as a standalone AFP file (fields before the first
  group + fields between groups + the group + Ends for the Begins still open), with the group's
  own TLEs as properties. A file may hold several BDT ... EDT documents: each is split with its
  own preamble and medium map, and a document with no groups is skipped. Its `framing` param
  (default `strict`) picks the `AfpFraming` the file is read with. Its `groupLevel` (default 1)
  picks the BNG nesting depth that is a document: groups above it are wrappers, written around
  each document under them, and their TLEs are inherited as properties (the document's win).
  Both split steps set
  `pageCount` and `format` (`pdf`/`afp`).
  `SplitPdfByDPartStep` is the third splitter: it reads the PDF 2.0 document-part tree
  (`pdf/DPartTree`: the catalog's `/DPartRoot`, `/DPartRootNode`, `/DParts` flat or as an array
  of arrays, nodes whose `/Start` and `/End` give a document's pages and whose `/DPM` holds its
  index values; a branch's range comes from its children) instead of page text. It maps `DPM`
  keys to properties through its `properties` param, uses `level` or else the file's
  `/RecordLevel` (which must be a whole number of 1 or more, with the root node as level 0), and
  fails the job if a page is in no document (so it can't be dropped silently) unless
  `uncoveredPages: ignore`. The tree is read with the project's own strict reader; if that fails
  or the file is encrypted, PDFBox saves a clean copy (`normalized-*.pdf` in the work folder,
  deleted when the step ends) that is read instead. Both PDF splitters copy pages with
  `PdfPages.importPage`, which removes `/DPart`, `/B`, `/PieceInfo` and link annotations, points
  kept annotations' `/P` at the copy, and cuts every other path to another page (a widget's
  `/Parent`, an action's destination): PDFBox's
  `importPage` keeps every key, and a PDF/VT page's `/DPart` leads to the whole tree, so without
  this each output would carry every other document's index values. `generate --dpart` writes
  the tree (and `/DPart` on every page); `workflows/statements-dpart.yaml` uses it.
  Both PDF splitters run their work through `HeapLimit.run`: it warns when the JVM's heap limit
  is below 64 MB + 1.8 KB per object (`PdfSize` reads `/Size` from the last trailer) + the file's
  size, falling back to 16x the file if there is no count (advice, never a refusal: the heap
  follows the object count, so a 19 MB file of five images splits in 32 MB and a 2 MB file of
  200,000 blank pages needs 336),
  and turns an `OutOfMemoryError` for "Java heap space" or "GC overhead limit exceeded" into a
  failed job (the engine leaves other Errors to escape, and so does `HeapLimit`, for any other
  kind). `SplitOutput.record` then sets the `documentBytes` job property and warns when the output
  is far larger than the input; it never fails a job. Their package-private constructors take a
  `LongSupplier` for the heap limit so tests can pretend it's small.
  Per-document index problems (`requiredProperties`, repeated TLEs, `MapProperties` rename
  conflicts, PDF index values over 2,000 characters, the database's column size) are appended
  to the `indexError` property through `IndexErrors`, never thrown, so routing sends them to
  `exceptions`; structural problems in the file fail the job.
  `PreflightPdfStep` (PRD-11) checks each PDF document with `pdf/PreflightChecker`: version,
  encryption, embedded fonts in page resources and nested Form XObjects (depth-capped at 16),
  page size within tolerance, and rotation. It sets `preflight` (`pass|fail`) and
  `preflightIssues`, and routing sends failures to `exceptions`. It reads dictionaries only. A
  file that can't be read is a failed document, not a crashed job, unless `failJob: true`.
  `MapPropertiesStep` renames properties (all at once; every name comes from the YAML).
  `SetJobPropsFromTextFileStep` (first in every sample workflow's receive phase) reads the job
  ticket `<input>.jobprops` (`name=value` lines) from the work folder into job properties
  (`PROTECTED` names, every job property the app sets such as `inputFileName` and
  `parentJobId`, are ignored; a control character fails the job); no file is a no-op unless
  `required: true`. `ErrorFolder` moves a failed job's ticket next to its input.
  `RouteDocuments` sets the `queue` document
  property (queue names are folder names: safe characters, no trailing `.`, no Windows device
  name, not `documents.csv` or `00001.pdf`-like, none differing only in case; checked at load
  and again by `WriteOutput` before it copies anything); `WriteOutput` writes each queue to `output/<jobId>/<queue>/`, keeping each
  document's file extension, and one `documents.csv` for the job, whose `position`, `sequence`
  and `file` columns are reserved (a property with one of those names fails the step). A CSV
  value or column name starting with `=`, `+`, `-`, `@`, tab or CR gets a leading `'` and is
  quoted, so a spreadsheet never runs it as a formula; plain numbers (`-12.50`) are left alone
  (Q-22). In an `AddBarcode` template, `${sequence}` is the job-wide mailing order and
  `${queuePosition}` the 1-based place in the document's queue (WriteOutput's `position`); after
  routing, barcodes use `${queuePosition}`, since each queue is its own print file (Q-20).
- **`input/`**: `InputDeviceConfig` loads `config/input-devices.yaml` (`{name, folder, glob,
  workflow}`) and validates it: unique names, **one device per folder** (compared normalized,
  case-insensitively on Windows), valid globs, existing workflow files. `InputDevices` builds
  every device's `WorkflowEngine` up front (bad workflow → startup fails), runs one
  `HotFolderWatcher` thread per device, and queues claimed jobs on one shared single-thread
  executor; its `onJobDone` callback is how tests wait without sleeping. A watcher that fails
  (folder deleted or not creatable) is restarted after the rescan interval; a file claimed after
  `close()` has shut the job queue goes back to its folder (`JobIntake.unclaim`). `JobIntake.claim(file,
  device)` sets the `inputDevice` job property, which a ticket can't override
  (`SetJobPropsFromTextFileStep.PROTECTED`). `App run` with no arguments uses the devices file;
  `run <workflow> [glob]` is a single `default` device on `hotfolder/`.
- **`input/HotFolderWatcher`** hands off a file only once its size (and its ticket's) stops
  changing, never hands off `*.jobprops` tickets, and logs a non-matching file once while it
  stays. Only plain files go (attributes read with `NOFOLLOW_LINKS`): a symbolic link, junction
  or other special file, or an input whose ticket is one, is left and logged once (Q-23);
  `JobIntake.claim` refuses them too, and `SetJobPropsFromTextFile` opens its ticket without
  following a link. Tests that need a symlink use `testsupport/Symlinks.createOrSkip`, which
  skips on Windows without the privilege. Its handler must **claim** the file (move it out of the folder) before returning;
  `JobIntake.claim` moves its `<input>.jobprops` ticket (name matched ignoring case) first and then the input into
  `work/<jobId>/`. If the ticket can't be moved, nothing moves; if the input can't, the ticket is
  moved back. Either way both stay in the folder and the watcher retries them: at once on
  `OVERFLOW`, and whenever 5 s pass with no new file (so a file locked on Windows, say, waits
  while files keep arriving). If moving the ticket back fails
  too, it stays in `work/<jobId>/` (logged as `could not undo a failed claim`) and a later
  rescan claims the input without it, so that job lacks the ticket's properties (`inputDevice`
  still comes from the device). The glob ignores case. Jobs run one at a time across all
  devices.
- **Interrupts:** `WorkflowEngine` fails an interrupted job (an `InterruptedException`, or any
  exception while the flag is set) with an "interrupted" message, clears the flag while it writes
  the error folder, then restores it. `RunExternalProgram` kills the program and its children on
  interrupt or timeout, and `WriteOutput` stops before its next copy. `InputDevices.close` waits
  its timeout, interrupts, then allows `INTERRUPT_GRACE` (15 s). `JdbcJobStore` rewrites a job's
  documents when they changed since its last save, and always for a `COMPLETE` job; rewriting
  gives them new ids.
- **`web/`** holds the servlets, registered with `@WebServlet`, and one filter, registered with
  `@WebFilter` (there is no `web.xml`). `WorkflowContextListener` (`@WebListener`) reads
  `PrintLabConfig` (environment first, then context params), starts the input devices and puts
  `ApiServices` in a context attribute. Endpoints: `GET /api/health`; `JobsServlet`
  (`GET /api/jobs`, `/api/jobs/{id}`, `/api/jobs/{id}/documents`, `POST /api/jobs/{id}/retry`);
  `DocumentsServlet` (`GET /api/documents` search, `/{id}/file`, `/{id}/structure`,
  `POST /api/documents/reprint`). Structure is parsed on the request thread, at most
  `MAX_STRUCTURE_PARSES` (2) at once; more get 503 with `Retry-After` (Q-26). API servlets extend `JsonServlet`: JSON errors, no stack
  traces, cross-site POSTs refused. `SecurityFilter` covers every path, static files included:
  a `Host` other than `localhost`, `127.0.0.1`, `[::1]` or a name in `PRINTLAB_ALLOWED_HOSTS`
  (ports ignored) gets 421 (DNS rebinding, Q-25), and every response sets
  `X-Frame-Options: DENY`, `Content-Security-Policy: frame-ancestors 'none'` and `nosniff`; it
  turns `sendError` into a one-line text body, so Tomcat's error page (with its version) never
  shows for the app's own errors (the image also turns that page's report and version off).
  Compose and the Jenkins deploy pass the host names they use.
- **`afp/`** reads MO:DCA, following the MO:DCA Reference AFPC-0004-11. `AfpReader` is a
  streaming `Iterator<StructuredField>` (one field in memory; bad bytes throw
  `AfpFormatException` with the byte offset); it enforces lengths 8-32,767, splits off the
  extension and strips padding. Bytes 6-7 are `reserved()`, not a sequence number. `FieldType`
  lists all 98 structured fields from Appendix E; Begin/End is the middle ID byte (`A8`/`A9`).
  `TleDecoder` reads triplets `01` (code page), `02` type `0B` (name) and `36` (value); text is
  EBCDIC via `Ebcdic` (IBM037 default, code page is a parameter). `Ebcdic.quote` quotes and
  escapes decoded text; use it for every file-derived name or value in output or a message.
  `AfpFraming` says what sits between fields: `STRICT` (the default, nothing), `PADDED` (CR, LF
  and NUL skipped), `RDW` (a 4-byte record descriptor word before each field), `BDW` (blocks of
  RDW records) or `AUTO` (picked from the first bytes). `AfpReader(in, framing)` parses an RDW
  or BDW record whole, then the field in it, which must fill it; offsets stay file offsets.
  `AfpSniffer` turns a non-AFP first byte into a hint (PDF, PostScript, PCL, text, descriptor
  words). `testdata/AfpFramer` writes each form (`generate-afp --framing`), so every framing has
  test input.
  `AfpDump` backs `App dump-afp` (`--framing`) and reports structural problems instead of stopping.
  `AfpWriter` and `TleEncoder` are the inverses (lengths computed, reserved bytes `0000`,
  `Ebcdic.encodeStrict` rejects characters the code page lacks).
  `AfpWriter.write(StructuredField)` copies a field read from a file (padding dropped). Build
  small AFP test input with `testsupport/AfpBytes`.
  A page's font is a `PageFont`: `CodedPageFont` (FOCA, `MCF`, EBCDIC) or `TrueTypePageFont`
  (`MDR` data-object font by full font name, UTF-16BE text, `embedded` in a print file level
  resource group or `referenced`). `DataObjectFont` encodes the MDR group and the inline
  `BRS`/`BOC`/`OCD`/`EOC`/`ERS` resource (layouts in its Javadoc). MCF and MDR share font local
  IDs, so `AfpReprintMark` avoids the MDR's IDs when it adds a coded font.
- **`pdf/`** reads PDF without PDFBox (ISO 32000-1, section 7); PDFBox stays as the test
  oracle (`PdfParserVsPdfBoxTest`, `PdfReaderVsPdfBoxTest`). `PdfLexer` tokenizes a byte array (it can `seek`, because
  PDFs are read from xref offsets) and decodes name `#xx` and string escapes. `PdfParser` builds
  the sealed `PdfObject` records (`PdfDictionary`, `PdfArray`, `PdfName`, `PdfString` (bytes),
  `PdfNumber`, `PdfBoolean`, `PdfNull`, `PdfReference`, `PdfStream` (raw, still filtered
  bytes)). It looks two tokens ahead to tell `12 0 R` from two numbers, and reads
  `n g obj ... endobj` with stream data, sized by `/Length`, which may be a reference resolved
  through the constructor's resolver. Null dictionary entries are dropped; nesting is capped at
  500 so bad input can't overflow the stack. Errors are `PdfFormatException` with the byte
  offset. `XrefReader` finds the last `startxref` and follows the `/Prev` chain (a loop
  fails), reading each `Section`: a classic table, a cross-reference stream (`/W`, `/Index`), or
  a hybrid table with `/XRefStm`. Sections are revisions numbered from the oldest; each object's
  newest entry wins, and `revision(n)` sees only sections 1 to n. An `Entry` is `Free`, `InFile`
  or `Compressed` (inside an object stream, decoded once and cached). Objects resolve lazily
  (cached; free, missing or wrong-generation references are `PdfNull`).
  `StreamDecoder` undoes `/FlateDecode` (with a decoded-size cap) and PNG predictors 10-15
  (`PngPredictor`), and throws `UnsupportedFilterException` for anything else, including the
  TIFF predictor.
  `ContentStreamParser` turns a page's decoded content (`PdfDocumentReader.content(page)`, its
  streams joined with newlines) into `Operation(operator, operands, offset)`; operands are the
  ordinary objects, any other keyword is an operator (not checked against `ContentOperators`,
  Annex A's 73). An inline image is one `BI` operation whose operand is a `PdfStream`; its data
  ends by `/L`, else the size its parameters give when unfiltered, else (or when that size
  doesn't end at `EI`) a scan for an `EI` followed by content (32 bytes with no control bytes
  and a token that lexes within them, so the scan stays linear). Operands are capped (1,000 per
  operator, 100,000 items per array); operators print with `#xx` escapes (`PdfLexer.printable`). PDFBox's `PDFStreamParser` is the oracle for operators but not inline
  images (3.0.3 loses what follows them).
  `GraphicsState` tracks the CTM (`q`/`Q` stack, at most 1,000 deep counting forms drawn, so a
  page of `q` can't fill the heap), the text state and the text matrices;
  `Matrix` uses the spec's row vectors (`a.multiply(b)` applies `a` first). `TextPositionExtractor`
  turns a page into `Glyph`s (top-left coordinates from the crop box clipped to the media box,
  as regions use and PDFBox does), following
  form XObjects; `Tf` looks its font up in the resources current when it runs and the state keeps
  the font dictionary, so a form without its own `Tf` uses its caller's font (8.10.1, as PDFBox
  does); fonts are `SimpleFont`s (`/Widths`, else the Standard 14 AFM files in the PDFBox
  jar; `SimpleEncoding` reads `encodings.txt`, Annex D). CID and Type 3 fonts, other encodings,
  built-in encodings (symbolic or embedded fonts with no base encoding), rotated pages and
  non-horizontal text throw `UnsupportedContentException`, never guessed text (and so does a
  fractional or overflowing `/Rotate`, `/Flags`, `/FirstChar` or `/Differences` code; whole reals
  like `32.0` are read, via `PdfNumber.wholeIntValue`, as PDFBox reads them); a page's content
  with its forms is capped (256 MiB drawn, 1,000,000 glyphs). `RegionTextExtractor`
  uses PDFBox's rule (the glyph's baseline start is in the rectangle), drops fake-bold copies as
  PDFBox does, but gives overlapping regions every glyph and orders lines top to bottom;
  `RegionExtractorVsPdfBoxTest` checks parity.
  `PdfDocumentReader` reads the version (header, raised by the catalog's `/Version`; none is
  rejected), the catalog, and the page tree, walked with a stack (a node seen twice fails), with
  `Resources`, `MediaBox`, `CropBox` and `Rotate` inherited into each `PdfPage`. `PdfString.text()`
  decodes UTF-16BE, UTF-8 (PDF 2.0) and PDFDocEncoding. `PdfDump` backs `App dump-pdf` (and
  `dump-pdf --xref`, the sections and what each update changed) and `App dump-content`
  (operators indented inside `q`/`Q`, `BT`/`ET`, marked content, each described) and `App
  dump-text` (`dumpText`: one line per `TextPositionExtractor` glyph, its text quoted with
  unprintable, combining and non-ASCII space characters as `\uXXXX`, then x, y from the
  top-left, width and size; anything `TextPositionExtractor` can't read or bad content ends it
  with `% stopped:`); names and strings print as PDF
  syntax, so file bytes never reach the terminal raw. Build small PDF
  test input with `testsupport/PdfBytes` (classic tables, cross-reference streams, object
  streams and incremental updates, all uncompressed); `testsupport/ClassicPdf` writes a seeded
  statement PDF with a classic table and a fixed `/ID` (the `fixtures/pdf/` fixture), while
  `generate` saves PDFBox's default compressed form.
- **`testdata/`**: `StatementDataGenerator` draws the statements for a seed, `StatementLayout`
  places their text, and `StatementPdfGenerator` / `StatementAfpGenerator` write them, so one
  seed gives the same statements in both formats (`AfpStatementWorkflowTest` checks that the PDF
  and AFP workflows give the same index). `StatementAfpGenerator.TleNames` picks the TLE names
  (`PROPERTY_NAMES` or `LEGACY`) and `FontChoice` the font (`generate-afp --font`: `embed`, the
  command's default, a per-run Liberation Sans subset whose full name, name ID 4, `SfntNames` tags to match the MDR; `reference`; `coded`, what the methods
  without a font still write, so seeded fixtures don't change). Its draw order is fixed: changing it changes
  every seeded run. The package is excluded from the coverage gate. `StatementPdfGenerator`
  draws in Liberation Sans (`testdata/LiberationSans`; SIL OFL 1.1, unmodified files and license
  in `src/main/resources/fonts/`), embedded per document as a subset simple TrueType font with
  `/WinAnsiEncoding`, the only kind `pdf/SimpleFont` reads; never switch it to Type0 or to a
  Standard 14 font. Changing the font or its subsetting changes `fixtures/pdf/two-statements.pdf`
  and its golden dumps (`DumpPdfTest.fixtureIsWhatClassicPdfWritesForSeed7`).
- **Dashboard** (`src/main/webapp/`): plain browser scripts with no JS build. `index.html` loads
  the libraries from WebJars (`/webjars/<name>/<version>/...`) as globals, in a fixed order, then
  `js/*.js` (an IIFE namespace `PrintLab`; `main.js` starts the app). The tests in
  `src/test/js/support/dashboard-dom.mjs` load the same scripts into jsdom, mapping WebJar URLs to
  `node_modules`, skip `main.js`, and stub `Backbone.ajax`.
  Only `ActionsController` POSTs (PRD-17); views trigger `retry:job`, `reprint:documents`,
  `document:toggle` and `selection:clear`, and a job page refreshes its models in place.

## Rules that tests enforce or the plan requires

- **Library versions are pinned in three places:** `pom.xml` properties (WebJars), the script
  tags in `src/main/webapp/index.html`, and `package.json`. `versions.test.mjs` fails if they
  disagree. Upgrades are their own PR and change all three. Use only Marionette 4.1.3's public
  v4 API.
- **`package.json` `overrides` pin `glob` 14.0.7, `minimatch` 11.0.10 and `ws` 8.23.1:** mocha
  12.0.3 still asks for `glob@^13` / `minimatch@^10.2` (GHSA-3g3m-2fjr-6pw4, GHSA-g3hv-75wg-m249,
  and later GHSA-cf2h-pxjq-68xw, GHSA-c859-jr93-m5j4), and jsdom 26.1.0 for `ws` 8.22.2
  (GHSA-37g9-w4hg-h9qr). Raise a pin when `npm audit` flags it; drop one once its parent depends
  on a patched version. `npm audit` should stay at 0. Don't run `npm audit fix --force`: it downgrades mocha to 11.0.0, which is still affected.
- **Templates must escape:** use `<%- %>`, never `<%= %>`. `security.test.mjs` scans
  `src/main/webapp/js`. More generally, scraped or file-derived values are always shown as text,
  never HTML (logs, API JSON, dashboard), and never as a spreadsheet formula (`documents.csv`).
- **Java tests use JUnit 4 only** (4.13.2 + AssertJ). Do not add JUnit 5 or Vintage. Test classes
  and methods are `public`; use the `TemporaryFolder` rule for files and `assertThrows`; put the
  message first in `assertEquals(message, expected, actual)`. Name tests after behavior
  (`failedJobMovesInputToErrorFolder`).
- **Deterministic tests:** seeded generators, no wall-clock time, no fixed sleeps. Never touch the
  real `hotfolder/`, `work/` or `output/`.
- **Test helpers** in `src/test/java/.../testsupport/`: `TestJobs.newJob` (job in a temp folder,
  fixed id `test0001`), `TestWorkflows.of`/`step`/`load` (`load` reads a real YAML and redirects
  `WriteOutput.outputDir`), `RecordingStep` (records calls, can throw on the Nth call),
  `TickingClock` (deterministic clock, +1 s per read), `AfpBytes` (builds AFP fields, TLEs and
  triplets as bytes), `PdfBytes` (builds a PDF from object text, with the xref offsets worked
  out), `ClassicPdf` (a seeded statement PDF, same bytes every time), `Barcodes` (renders a page and
  decodes the `AddBarcode` symbol in a box), `Symlinks` (makes a symlink or skips the test where the
  process can't). Always give the engine an `errorDir` under
  the temp folder.
  `web/TomcatTestServer` is embedded Tomcat on a random port for HTTP-level servlet tests.
  Fixtures go in `src/test/resources/fixtures/` and are loaded from the classpath. Update golden
  files deliberately, never to make a test pass.

## PR conventions

- "Phase" means two things here: the **workflow phases** (`Phase`, receive ... complete) and the
  **plan phases** in `PR_PLAN.md`'s headings and the PRD tables' "Plan phase" column. Say which.

- Plan item numbers are not GitHub PR numbers. Branch: `feature/07-pdf-object-reader`; PR title:
  `PR 7: PDF object reader`. One concern per PR, with tests in the same PR.
- When a PR settles an open question, record the answer in `docs/OPEN_QUESTIONS.md` and update the
  PRD (and `PR_PLAN.md` if test names or scope change) in that same PR.
- Tick the README roadmap checkbox in the PR that completes the item.
- PR description: what and why, tests added, how to test manually, screenshots for UI changes.
