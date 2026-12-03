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
});
