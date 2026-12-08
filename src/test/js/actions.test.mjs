import assert from 'node:assert/strict';
import { loadDashboard, deferredAjax } from './support/dashboard-dom.mjs';

const failedStep = {
  name: 'split', phase: 'PREPARE', outcome: 'FAILED', startedAt: '2026-01-01T00:00:00Z',
};

const failedJob = {
  id: 'job-1',
  state: 'ERROR',
  phase: 'PREPARE',
  currentStep: 'split',
  errorMessage: 'disk full',
  properties: {},
  documentCount: 0,
  steps: [failedStep],
};

const completeJob = {
  ...failedJob,
  state: 'COMPLETE',
  phase: 'COMPLETE',
  currentStep: null,
  errorMessage: null,
  documentCount: 1,
  steps: [
    { ...failedStep, outcome: 'RETRIED' },
    { ...failedStep, outcome: 'COMPLETED', startedAt: '2026-01-01T00:01:00Z' },
  ],
};

const documents = [
  { id: 1, jobId: 'job-1', sequence: 1, queue: 'standard', properties: { name: 'A' } },
];

/** Timeouts that run only when the test says so. */
function manualTimers() {
  const pending = new Map();
  let next = 0;
  return {
    pending,
    setTimeout(fn) {
      pending.set(++next, fn);
      return next;
    },
    clearTimeout(id) {
      pending.delete(id);
    },
    run() {
      const due = [...pending.values()];
      pending.clear();
      due.forEach((fn) => fn());
    },
  };
}

/** The dashboard on job-1's page, with every request held until the test answers it. */
function openJob(job, { confirm = () => true } = {}) {
  const ajax = deferredAjax();
  const timers = manualTimers();
  const window = loadDashboard({ ajax, url: 'http://localhost/#jobs/job-1' });
  const asked = [];
  const app = new window.PrintLab.DashboardApp({
    timers,
    confirm: (message) => {
      asked.push(message);
      return confirm();
    },
  });
  app.start();
  const open = (url) => ajax.requests.filter((r) => r.url === url && !r.settled);
  const answer = (body, docs = []) => {
    open('api/jobs/job-1')[0].respond(body);
    open('api/jobs/job-1/documents?limit=500')[0].respond(
      docs, { 'X-Total-Count': String(docs.length) });
  };
  answer(job);
  const main = () => window.document.querySelector('#app .shell-main');
  const button = () => main().querySelector('.retry-job');
  const posts = () => ajax.requests.filter((r) => r.options.type === 'POST');
  return { window, app, ajax, timers, asked, answer, open, main, button, posts };
}

describe('dashboard actions', () => {
  it('onlyAFailedJobOffersRetry', () => {
    assert.ok(openJob(failedJob).button());
    assert.equal(openJob(completeJob).button(), null);
  });

  it('retryAsksFirstAndSendsNothingWhenDeclined', () => {
    const page = openJob(failedJob, { confirm: () => false });

    page.button().click();

    assert.equal(page.asked.length, 1);
    assert.match(page.asked[0], /job-1/);
    assert.equal(page.posts().length, 0);
  });

  it('buttonsDisabledWhileRequestInFlight', () => {
    const page = openJob(failedJob);

    page.button().click();
    assert.equal(page.button().disabled, true);
    page.button().click();

    assert.equal(page.posts().length, 1, 'a second click sends nothing');
    assert.equal(page.posts()[0].url, 'api/jobs/job-1/retry');
  });

  it('showsErrorMessageWhenApiFails', () => {
    const page = openJob(failedJob);
    page.button().click();

    page.posts()[0].xhr.responseJSON = { error: 'job job-1 is <b>already</b> running' };
    page.posts()[0].fail(409);

    const error = page.main().querySelector('.action-error');
    assert.equal(error.textContent,
      'Could not retry the job: job job-1 is <b>already</b> running (HTTP 409).');
    assert.equal(error.querySelector('b'), null, 'shown as text');
    assert.equal(page.button().disabled, false, 'the page stays usable');
  });

  it('queuedRetryRefreshesUntilTheJobsHistoryMovesAndItFinishes', () => {
    const page = openJob(failedJob);
    page.button().click();
    page.posts()[0].respond({ jobId: 'job-1', step: 'split', status: 'queued' });

    page.answer(failedJob);
    assert.match(page.main().querySelector('.action-message').textContent,
      /Retry queued from step split/);
    assert.equal(page.button().disabled, true, 'no second retry while it is queued');

    page.timers.run();
    page.answer(completeJob, documents);

    assert.match(page.main().querySelector('h2').textContent, /COMPLETE/);
    assert.equal(page.main().querySelector('.job-error'), null);
    assert.equal(page.main().querySelector('.action-message').textContent, '');
    assert.equal(page.button(), null);
    assert.equal(page.main().querySelectorAll('.step-row').length, 2);
    assert.equal(page.main().querySelectorAll('.document-row').length, 1);
    assert.equal(page.timers.pending.size, 0, 'a finished job is not refreshed');
  });

  // The server saves a resumed job as ERROR with a RETRIED step until that step finishes.
  const resuming = {
    ...failedJob,
    errorMessage: null,
    steps: [failedStep, { ...failedStep, outcome: 'RETRIED' }],
  };

  it('keepsRefreshingWhileTheResumedStepIsStillRunning', () => {
    const page = openJob(failedJob);
    page.button().click();
    page.posts()[0].respond({ jobId: 'job-1', step: 'split', status: 'queued' });

    page.answer(resuming);

    assert.equal(page.timers.pending.size, 1, 'the job is not finished yet');
    assert.equal(page.button().disabled, true);
    page.timers.run();
    page.answer(completeJob, documents);
    assert.equal(page.button(), null);
    assert.equal(page.timers.pending.size, 0);
  });

  it('aPageOpenedDuringARetryRefreshes', () => {
    assert.equal(openJob(resuming).timers.pending.size, 1);
  });

  it('aRetryThatFailsAgainStopsPollingAndCanBeRetried', () => {
    const page = openJob(failedJob);
    page.button().click();
    page.posts()[0].respond({ jobId: 'job-1', step: 'split', status: 'queued' });
    page.answer(resuming);
    page.timers.run();
    page.answer({
      ...failedJob,
      errorMessage: 'input still unreadable',
      steps: [...resuming.steps, { ...failedStep, startedAt: '2026-01-01T00:01:00Z' }],
    });

    assert.match(page.main().querySelector('.job-error').textContent, /input still unreadable/);
    assert.equal(page.main().querySelector('.action-message').textContent, '');
    assert.equal(page.timers.pending.size, 0);
    assert.equal(page.button().disabled, false);
    page.button().click();
    assert.equal(page.posts().length, 2);
  });

  it('aRefreshKeepsTheChosenQueueTabAndItsFocus', () => {
    const running = { ...failedJob, state: 'PROCESSING', errorMessage: null };
    const page = openJob(running);
    const second = { id: 2, jobId: 'job-1', sequence: 2, queue: 'exceptions', properties: {} };
    page.timers.run();
    page.answer({ ...running, documentCount: 2 }, [documents[0], second]);
    const tab = () => page.main().querySelector('.queue-tab[data-queue="exceptions"]');
    tab().focus();
    tab().click();

    page.timers.run();
    page.answer({ ...running, documentCount: 3 }, [documents[0], second, { ...second, id: 3 }]);

    assert.equal(tab().textContent, 'exceptions (2)');
    assert.equal(tab().getAttribute('aria-pressed'), 'true');
    assert.equal(page.window.document.activeElement, tab());
    assert.equal(page.main().querySelectorAll('.document-row').length, 2);
  });

  it('aQueueNameWithAQuoteKeepsItsFocusAndTheRefreshing', () => {
    // Queue names come from workflow YAML; one with " used to throw from a built selector and
    // stop the page refreshing (review 7, L2).
    const running = { ...failedJob, state: 'PROCESSING', errorMessage: null };
    const page = openJob(running);
    const odd = { id: 2, jobId: 'job-1', sequence: 2, queue: 'a"b]\\', properties: {} };
    page.timers.run();
    page.answer({ ...running, documentCount: 2 }, [documents[0], odd]);
    const tab = () => [...page.main().querySelectorAll('.queue-tab')]
      .find((t) => t.getAttribute('data-queue') === odd.queue);
    tab().focus();
    tab().click();

    page.timers.run();
    page.answer({ ...running, documentCount: 3 }, [documents[0], odd, { ...odd, id: 3 }]);

    assert.equal(page.window.document.activeElement, tab());
    assert.equal(tab().getAttribute('aria-pressed'), 'true');
    assert.equal(page.timers.pending.size, 1, 'the page keeps refreshing');
  });

  it('aViewThatThrowsOnRefreshDoesNotStopTheRefreshing', () => {
    const running = { ...failedJob, state: 'PROCESSING', errorMessage: null };
    const page = openJob(running);
    page.window.PrintLab.DocumentsView.prototype.refresh = () => {
      throw new Error('view broke');
    };

    page.timers.run();
    assert.throws(() => page.answer({ ...running, documentCount: 1 }, documents), /view broke/);

    assert.equal(page.timers.pending.size, 1, 'the next refresh is still scheduled');
  });

  it('anUnfinishedJobRefreshesAndKeepsItsPageWhenARefreshFails', () => {
    const page = openJob({ ...failedJob, state: 'PROCESSING', errorMessage: null });
    assert.equal(page.timers.pending.size, 1);

    page.timers.run();
    page.open('api/jobs/job-1')[0].fail(503);

    assert.match(page.main().querySelector('h2').textContent, /PROCESSING/);
    assert.match(page.main().querySelector('.action-stale').textContent, /HTTP 503/);
    page.timers.run();
    page.answer(completeJob, documents);
    assert.equal(page.main().querySelector('.action-stale'), null);
  });

  it('leavingThePageMidRequestDoesNotUpdateDestroyedViews', () => {
    const page = openJob(failedJob);
    page.button().click();
    const post = page.posts()[0];

    page.app.router.navigate('search', { trigger: true });
    post.respond({ jobId: 'job-1', step: 'split', status: 'queued' });

    assert.equal(post.aborted, true);
    assert.equal(page.open('api/jobs/job-1').length, 0, 'no refresh follows');
    assert.equal(page.main().querySelector('.job-detail'), null);
    assert.equal(page.timers.pending.size, 0);
  });

  it('leavingAnUnfinishedJobStopsItsRefresh', () => {
    const page = openJob({ ...failedJob, state: 'PROCESSING' });

    page.app.router.navigate('search', { trigger: true });

    assert.equal(page.timers.pending.size, 0);
  });

  const done = { ...completeJob, documentCount: 3 };
  const three = [1, 2, 3].map((id) => ({ ...documents[0], id, sequence: id }));
  const REPRINT = 'api/documents/reprint';

  /** job-1's page, complete, with three documents. */
  function openDocuments(options) {
    const page = openJob({ ...done, state: 'PROCESSING' }, options);
    page.timers.run();
    page.answer(done, three);
    page.box = (id) => page.main().querySelector('.select-document[value="' + id + '"]');
    page.reprintButton = () => page.main().querySelector('.reprint');
    page.reprints = () => page.posts().filter((r) => r.url === REPRINT);
    return page;
  }

  it('reprintSendsSelectedIdsOnly', () => {
    const page = openDocuments();
    assert.equal(page.reprintButton().disabled, true, 'nothing is ticked yet');

    page.box(3).click();
    page.box(1).click();
    page.box(2).click();
    page.box(2).click();
    assert.match(page.main().querySelector('.selection-count').textContent, /2 documents/);
    page.reprintButton().click();

    assert.match(page.asked[0], /Reprint 2 documents from job job-1/);
    const sent = page.reprints()[0].options;
    assert.deepEqual(JSON.parse(sent.data), { documentIds: [1, 3] });
    assert.equal(sent.contentType, 'application/json');
    assert.match(sent.headers['Idempotency-Key'], /^[0-9a-f]{32}$/);
    assert.equal(page.reprintButton().disabled, true);
    assert.equal(page.box(1).disabled, true, 'the selection is fixed while it is sent');
    page.reprintButton().click();
    assert.equal(page.reprints().length, 1);
  });

  it('declinedReprintSendsNothing', () => {
    const page = openDocuments({ confirm: () => false });
    page.box(1).click();

    page.reprintButton().click();

    assert.equal(page.reprints().length, 0);
    assert.equal(page.box(1).checked, true);
  });

  it('successfulReprintRefreshesJobsAndNavigatesToChild', () => {
    const page = openDocuments();
    page.box(2).click();
    page.reprintButton().click();

    page.reprints()[0].respond({ jobId: 'job-2', parentJobId: 'job-1', documents: 1 });

    assert.equal(page.window.location.hash, '#jobs/job-2');
    page.open('api/jobs/job-2')[0].respond({ ...done, id: 'job-2', state: 'PROCESSING' });
    page.open('api/jobs/job-2/documents?limit=500')[0].respond([], { 'X-Total-Count': '0' });
    assert.match(page.main().querySelector('h2').textContent, /job-2/);
    assert.match(page.main().querySelector('.action-message').textContent,
      /Reprint of 1 document from job job-1/);
    assert.equal(page.timers.pending.size, 1, 'the child is watched until it finishes');

    page.app.router.navigate('jobs', { trigger: true });
    assert.equal(page.ajax.requests.filter((r) => r.url.startsWith('api/jobs?')).length, 1, 'the jobs list is loaded afresh');
  });

  it('showsReprintErrorByTheButtonAndKeepsTheSelection', () => {
    const page = openDocuments();
    page.box(1).click();
    page.reprintButton().click();

    page.reprints()[0].xhr.responseJSON = { error: 'no input devices are running' };
    page.reprints()[0].fail(503);

    const errors = page.main().querySelectorAll('.action-error');
    assert.equal(errors.length, 1);
    assert.equal(errors[0].textContent,
      'Could not reprint: no input devices are running (HTTP 503).');
    assert.ok(errors[0].closest('.reprint-bar'));
    assert.equal(page.box(1).checked, true);
    assert.equal(page.reprintButton().disabled, false);
  });

  it('repeatingAReprintWithNoAnswerReusesItsKey', () => {
    const page = openDocuments();
    const key = (n) => page.reprints()[n].options.headers['Idempotency-Key'];
    page.box(1).click();
    page.reprintButton().click();
    page.reprints()[0].fail(0);

    page.reprintButton().click();
    assert.equal(key(1), key(0), 'the same documents, still unanswered');
    page.reprints()[1].fail(0);
    page.box(2).click();
    page.reprintButton().click();
    assert.notEqual(key(2), key(0), 'other documents');
    page.reprints()[2].respond({ jobId: 'job-2', parentJobId: 'job-1', documents: 2 });
  });

  it('theSelectionSurvivesARefresh', () => {
    const page = openJob({ ...done, state: 'PROCESSING' });
    const box = (id) => page.main().querySelector('.select-document[value="' + id + '"]');
    page.timers.run();
    page.answer({ ...done, state: 'PROCESSING' }, three);
    box(1).click();
    box(2).click();

    page.timers.run();
    page.answer(done, [three[0], three[2]]);

    assert.equal(box(1).checked, true);
    assert.match(page.main().querySelector('.selection-count').textContent, /1 document /);
  });

  it('aRefreshKeepsTheFocusOnADocumentsCheckboxAndLink', () => {
    const running = { ...done, state: 'PROCESSING' };
    const page = openJob(running);
    page.timers.run();
    page.answer(running, three);
    const focused = () => page.window.document.activeElement;
    const box = () => page.main().querySelector('.select-document[value="2"]');
    const link = () => page.main().querySelector('a[href="api/documents/3/file"]');
    box().focus();

    page.timers.run();
    page.answer(running, [three[1], three[2]]);
    assert.equal(focused(), box(), 'the checkbox of the same document');

    link().focus();
    page.timers.run();
    page.answer(running, three);
    assert.equal(focused(), link(), 'the same link');
  });

  it('aSelectionHoldsOneJobsDocumentsOnly', () => {
    const ajax = deferredAjax();
    const window = loadDashboard({
      ajax, url: 'http://localhost/#search?property=zip&value=1',
    });
    new window.PrintLab.DashboardApp({ confirm: () => true }).start();
    ajax.requests.find((r) => r.url.startsWith('api/documents?')).respond(
      [three[0], { ...three[1], jobId: 'job-9' }, three[2]], { 'X-Total-Count': '3' });
    const box = (id) =>
      window.document.querySelector('.select-document[value="' + id + '"]');

    box(1).click();

    assert.equal(box(2).disabled, true, 'another job');
    assert.equal(box(3).disabled, false);
    assert.match(window.document.querySelector('.selection-note').textContent,
      /job job-1.*other jobs/);
    window.document.querySelector('.clear-selection').click();
    assert.equal(box(1).checked, false);
    assert.equal(box(2).disabled, false);
  });
});
