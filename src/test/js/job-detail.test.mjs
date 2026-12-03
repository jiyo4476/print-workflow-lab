import assert from 'node:assert/strict';
import { loadDashboard, routedAjax, deferredAjax } from './support/dashboard-dom.mjs';

const job = {
  id: 'job-1',
  state: 'COMPLETE',
  phase: 'COMPLETE',
  currentStep: null,
  errorMessage: null,
  properties: { accountNumber: '1234567890' },
  documentCount: 3,
  steps: [{ name: 'split', phase: 'PREPARE', outcome: 'COMPLETED' }],
};

const documents = [
  { id: 1, jobId: 'job-1', sequence: 1, queue: 'standard', properties: { name: 'A' } },
  { id: 2, jobId: 'job-1', sequence: 2, queue: 'standard', properties: { name: 'B' } },
  { id: 3, jobId: 'job-1', sequence: 3, queue: 'exceptions', properties: { name: 'C' } },
];

function detailFor(window, documentsTotal) {
  const { Job, StepCollection, JobDocumentCollection, JobDetailView } = window.PrintLab;
  const model = new Job(job);
  const docs = new JobDocumentCollection(documents, { jobId: 'job-1' });
  const view = new JobDetailView({
    model,
    documents: docs,
    documentsTotal,
    steps: new StepCollection(job.steps),
  });
  view.render();
  return view;
}

describe('job detail', () => {
  it('switchingQueueFiltersDocumentsWithoutRefetch', () => {
    const ajax = deferredAjax();
    const window = loadDashboard({ ajax });
    window.Backbone.ajax = ajax;
    const view = detailFor(window);
    assert.equal(view.el.querySelectorAll('.document-row').length, 3, 'all documents at first');
    const requestsBefore = ajax.requests.length;

    view.el.querySelector('[data-queue="exceptions"]').click();

    const rows = view.el.querySelectorAll('.document-row');
    assert.equal(rows.length, 1);
    assert.match(rows[0].textContent, /C/);
    assert.equal(
      view.el.querySelector('[data-queue="exceptions"]').getAttribute('aria-pressed'),
      'true',
    );
    assert.equal(ajax.requests.length, requestsBefore, 'no request for a queue switch');

    view.el.querySelector('[data-queue=""]').click();
    assert.equal(view.el.querySelectorAll('.document-row').length, 3);
  });

  it('showsTheJobsPropertiesAndStepTimeline', () => {
    const window = loadDashboard();
    const view = detailFor(window);

    assert.match(view.el.querySelector('.properties dd').textContent, /1234567890/);
    assert.equal(view.el.querySelectorAll('.step-row').length, 1);
    assert.match(view.el.querySelector('.step-row').textContent, /split/);
  });

  it('failedLoadShowsErrorWithRetry', () => {
    const routes = {
      'api/health': { body: { status: 'UP' } },
      'api/jobs/job-1': { status: 503 },
      'api/jobs/job-1/documents': { body: [] },
    };
    const ajax = routedAjax(routes);
    const window = loadDashboard({ ajax, url: 'http://localhost/#jobs/job-1' });
    new window.PrintLab.DashboardApp().start();
    const main = () => window.document.querySelector('#app .shell-main');

    assert.match(main().querySelector('.error-state').textContent, /HTTP 503/);
    const retry = main().querySelector('.error-state .retry');
    assert.ok(retry, 'a Retry button is offered');

    routes['api/jobs/job-1'] = { body: job };
    const before = ajax.calls.filter((c) => c.url === 'api/jobs/job-1').length;
    retry.click();

    assert.equal(ajax.calls.filter((c) => c.url === 'api/jobs/job-1').length, before + 1);
    assert.match(main().querySelector('h2').textContent, /Job job-1/);
  });

  it('showsHowManyDocumentsAreLoadedWhenTheJobHasMore', () => {
    const view = detailFor(loadDashboard(), 1200);
    assert.match(view.el.textContent, /Showing the first 3 of 1200 documents/);
  });

  it('noNoteWhenEveryDocumentIsLoaded', () => {
    const view = detailFor(loadDashboard(), 3);
    assert.doesNotMatch(view.el.textContent, /Showing the first/);
  });

  it('documentsTotalComesFromTheResponseHeader', () => {
    const ajax = deferredAjax();
    const window = loadDashboard({ ajax });
    const controller = new window.PrintLab.JobDetailController({ id: 'job-1' });
    let loaded = null;
    controller.on('loaded', (result) => { loaded = result; });
    controller.load();

    ajax.requests[0].respond(job);
    ajax.requests[1].respond(documents, { 'X-Total-Count': '1200' });

    assert.equal(loaded.documentsTotal, 1200);
    assert.equal(loaded.documents.length, 3);
  });

  it('phaseBarMarksDonePhasesAndTheFailedOne', () => {
    const { phaseSteps } = loadDashboard().PrintLab;
    const failed = Array.from(phaseSteps('ERROR', 'ASSEMBLE'), (p) => p.status);
    assert.deepEqual(failed, ['done', 'done', 'failed', 'todo', 'todo', 'todo']);
    const running = Array.from(phaseSteps('PROCESSING', 'PRINT'), (p) => p.status);
    assert.deepEqual(running, ['done', 'done', 'done', 'current', 'todo', 'todo']);
    const complete = Array.from(phaseSteps('COMPLETE', 'COMPLETE'), (p) => p.status);
    assert.deepEqual(complete, ['done', 'done', 'done', 'done', 'done', 'done']);
  });

  it('detailShowsThePhaseBarWithTheCurrentStepMarked', () => {
    const window = loadDashboard();
    const { Job, StepCollection, JobDocumentCollection, JobDetailView } = window.PrintLab;
    const view = new JobDetailView({
      model: new Job({ ...job, state: 'ERROR', phase: 'ASSEMBLE' }),
      documents: new JobDocumentCollection([], { jobId: 'job-1' }),
      steps: new StepCollection([]),
    });
    view.render();

    const phases = [...view.el.querySelectorAll('.phase-bar li')];
    assert.equal(phases.length, 6);
    assert.ok(phases[2].classList.contains('phase-failed'));
    assert.equal(phases[2].getAttribute('aria-current'), 'step');
    assert.match(phases[2].textContent, /assemble \(failed\)/);
  });

  it('stepsShowDurationsAndBadgeOnlyOutcomesThatNeedAttention', () => {
    const window = loadDashboard();
    const { StepsView, StepCollection } = window.PrintLab;
    const view = new StepsView({ collection: new StepCollection([
      { name: 'split', phase: 'PREPARE', outcome: 'COMPLETED',
        startedAt: '2026-01-01T00:00:01Z', finishedAt: '2026-01-01T00:00:03.500Z' },
      { name: 'preflight', phase: 'PREPARE', outcome: 'SKIPPED' },
      { name: 'route', phase: 'ASSEMBLE', outcome: 'FAILED',
        startedAt: '2026-01-01T00:00:04Z', finishedAt: '2026-01-01T00:00:04.250Z' },
    ]) });
    view.render();

    const rows = view.el.querySelectorAll('.step-row');
    assert.equal(rows[0].querySelector('.badge'), null, 'a completed step has a tick, no badge');
    assert.match(rows[0].querySelector('.visually-hidden').textContent, /COMPLETED/);
    assert.equal(rows[0].querySelector('.step-duration').textContent, '2.5 s');
    assert.ok(rows[1].querySelector('.badge-neutral'), 'a skipped step is grey, not amber');
    assert.ok(rows[2].querySelector('.badge-error'));
    assert.equal(rows[2].querySelector('.step-duration').textContent, '250 ms');
  });

  it('jobDocumentsHaveNoJobColumn', () => {
    const view = detailFor(loadDashboard());
    const headers = [...view.el.querySelectorAll('.documents th')].map((th) => th.textContent);
    assert.ok(!headers.includes('Job'));
    assert.equal(view.el.querySelector('.document-row').children.length, headers.length);
  });

  it('breadcrumbLinksBackToTheJobsList', () => {
    const view = detailFor(loadDashboard());
    const crumb = view.el.querySelector('.breadcrumb');
    assert.equal(crumb.querySelector('a').getAttribute('href'), '#jobs');
    assert.equal(crumb.querySelector('[aria-current="page"]').textContent, 'job-1');
  });
});
