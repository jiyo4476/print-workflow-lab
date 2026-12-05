# PRD-17 — Dashboard actions: reprint, retry, exception queue

| Plan phase | Size | Depends on | Branch |
|---|---|---|---|
| Dashboard | M | 15, 16 | `feature/17-dashboard-actions` |

## Summary

Add the operator actions to the Marionette.js v4 dashboard: reprint selected documents, retry a
failed job, and work through an **Exceptions** view listing exception-queue documents across all
jobs.

## Why

With this PRD the demo is complete: a bad statement lands in exceptions, the operator finds it,
reprints a good one by account number, and watches the child job finish, all from the browser.
It also shows careful UI work around side effects: confirmation, no double submits, and correct
behavior if the user leaves mid-request.

## Users and scenarios

- **Operator** opens Exceptions, sees five statements with invalid zips, and checks their
  properties.
- **Operator** searches an account, selects its statement, clicks **Reprint**, confirms, and
  follows the link to the new child job.
- **Operator** opens a failed job and clicks **Retry** once the cause is fixed.

## Goals

- Document selection, **Reprint**, **Retry** and an **Exceptions** view (`#exceptions`).
- An `ActionsController` (`MnObject`) that performs POSTs; Views only emit intent.
- Confirmation, an inline result, disabled buttons while a request is in flight, and a link to
  the child job.

## Non-goals

- Bulk actions across jobs other than reprint, editing document properties, or releasing
  documents from exceptions back into the job.
- Undo.

## Requirements

**Functional**
- **FR-1** Views trigger `reprint:documents` (with the selected ids) and `retry:job`; they never
  call the API directly.
- **FR-2** Reprint sends only the selected document ids. Retry calls the retry endpoint for the
  shown job.
- **FR-3** Both actions ask for confirmation first.
- **FR-4** Buttons are disabled while a request is in flight; a second click sends nothing.
- **FR-5** On success, the affected collection refreshes and the app navigates to the child job
  (reprint) or stays on the job with its new state (retry).
- **FR-6** API errors show a readable message inline; the page stays usable.
- **FR-7** If the user navigates away mid-request, the response doesn't touch destroyed views.
- **FR-8** The Exceptions view lists exception-queue documents across jobs by calling
  `GET /api/documents?queue=exceptions` (PRD-14 FR-4), a page at a time with `limit` and `offset`
  ([Q-08](../OPEN_QUESTIONS.md#q-08--exceptions-endpoint)). There is no separate exceptions
  endpoint.

- **FR-9** `POST /api/documents/reprint` accepts an `Idempotency-Key` header (1 to 255 printable
  ASCII characters, no spaces). A repeat with the same key and document ids answers 201 with the
  child already made; the same key with other ids is a 409. The key is stored with the child job,
  so it survives a restart. This is PRD-15's NFR-1, deferred to this PR.

**Non-functional**
- **NFR-1** Same Marionette 4 rules and escaped templates as PRD-16.
- **NFR-2** The dashboard can't be framed (`X-Frame-Options: DENY`, `Content-Security-Policy:
  frame-ancestors 'none'`), and is answered only for allowed host names (PRD-14 FR-11). A framed
  dashboard's own POSTs carry `Sec-Fetch-Site: same-origin`, so without this a page could trick
  an operator into clicking Retry or Reprint, and a DNS-rebound page could post them itself.

## Design notes

- The `ActionsController` holds the in-flight `jqXHR`; `onDestroy` aborts it, which covers
  FR-7.
- Selection state lives in a Backbone Model owned by the controller, not in the Views.

## Acceptance criteria

| # | Criterion | Verified by |
|---|---|---|
| AC-1 | Reprint sends only the selected ids | `actions.test.mjs: reprintSendsSelectedIdsOnly` |
| AC-2 | No double submit while in flight | `buttonsDisabledWhileRequestInFlight` |
| AC-3 | API failures show a message | `showsErrorMessageWhenApiFails` |
| AC-4 | A successful reprint refreshes jobs and navigates to the child | `successfulReprintRefreshesJobsAndNavigatesToChild` |
| AC-5 | Leaving mid-request doesn't update destroyed views | `leavingThePageMidRequestDoesNotUpdateDestroyedViews` |
| AC-6 | The Exceptions view requests `queue=exceptions` and pages through results | `exceptions.test.mjs: requestsExceptionsQueueWithPaging` |

| AC-7 | A repeated reprint with the same key makes no second child | `ActionsApiTest: reprintWithSameIdempotencyKeyReturnsTheSameChild` |

## Test plan

- JUnit — `ActionsApiTest`: the same key returns the same child, also after a restart; a key
  reused for other documents is a 409; a child that couldn't be queued frees its key.

- Mocha + jsdom — `actions.test.mjs`: `reprintSendsSelectedIdsOnly`,
  `buttonsDisabledWhileRequestInFlight`, `showsErrorMessageWhenApiFails`,
  `successfulReprintRefreshesJobsAndNavigatesToChild`,
  `leavingThePageMidRequestDoesNotUpdateDestroyedViews`
- Mocha + jsdom — `exceptions.test.mjs`: `requestsExceptionsQueueWithPaging`
- The server side of the filter is tested in PRD-14's `DocumentsApiTest`.
- Manual demo script in the PR:
  1. Generate a run with bad addresses.
  2. Find one in Exceptions.
  3. Reprint a good statement by account number.
  4. See the child job complete.

## Risks and open questions

Decisions for this PR are tracked in [`docs/OPEN_QUESTIONS.md`](../OPEN_QUESTIONS.md) (Q-08). Record the answers there and here.

- **Decided:** a selection holds documents from one job only (Q-06). Once a document is ticked
  in a list that spans jobs, the other jobs' rows are disabled and the page says why.
- **Decided:** after an action the job page refreshes every few seconds until the job finishes, so
  an operator can watch a child job complete.
- **Decided:** after **Retry** the page says the retry is queued, since the job can still read
  `ERROR`, and keeps refreshing until its step history changes.
- **Found while building:** a resumed job is saved as `ERROR`, with a `RETRIED` step last, until
  the resumed step finishes. The job page treats that as still running and keeps refreshing. The
  jobs list shows `ERROR` for that time, and a page opened during a retry offers **Retry**, which
  the server refuses with 409. Showing `PROCESSING` instead would need another way to recover a
  job whose app stopped mid-retry, so the server is unchanged.
- **Decided:** a selection belongs to the page on screen. It clears on paging, on a new search and
  on leaving, so a reprint never includes documents the operator can't see on that page. (A job
  page's queue tabs do hide ticked rows; the count by the button includes them.)
- **Decided:** the dashboard keeps no jobs collection between pages, so "the affected collection
  refreshes" (FR-5) means the child job's page loads and is watched, and the jobs list loads
  afresh when opened.
- **Decided:** a reprint that got no answer keeps its idempotency key until the page is reloaded,
  so sending the same documents again returns the child already made, even after leaving the page.
- **Decided (Q-08):** the Exceptions view uses `GET /api/documents?queue=exceptions` with
  `limit` and `offset`; there's no dedicated exceptions endpoint.
- **Decided (Q-24):** the security review's clickjacking and DNS-rebinding findings are closed by
  NFR-2, in the server, so the dashboard's scripts are unchanged.

## Definition of done

- Shared DoD, plus: a short screen recording or GIF of the demo flow attached to the PR.
