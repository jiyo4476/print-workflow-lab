import assert from 'node:assert/strict';
import { loadDashboard, routedAjax, failWith } from './support/dashboard-dom.mjs';

function start(window) {
  const app = new window.PrintLab.DashboardApp();
  app.start();
  return app;
}

const healthy = {
  'api/health': { body: { status: 'UP' } },
  'api/jobs': { body: [] },
};

describe('DashboardApp', () => {
  it('startShowsShellWithHeaderNavigationAndJobs', () => {
    const window = loadDashboard({ ajax: routedAjax(healthy) });
    start(window);
    const root = window.document.getElementById('app');
    assert.equal(root.querySelector('h1').textContent, 'Print Workflow Lab');
    const links = [...root.querySelectorAll('.shell-nav a')].map((a) => a.getAttribute('href'));
    assert.deepEqual(links, ['#jobs', '#search', '#exceptions']);
    assert.ok(root.querySelector('.shell-main .jobs-list'), 'the default route is the jobs list');
  });

  it('startChecksHealthAndShowsUp', () => {
    const ajax = routedAjax(healthy);
    const window = loadDashboard({ ajax });
    start(window);
    const healthCalls = ajax.calls.filter((c) => c.url === 'api/health');
    assert.equal(healthCalls.length, 1);
    const badge = window.document.querySelector('#app .shell-health .health-status');
    assert.equal(badge.textContent, 'API up');
  });

  it('unreachableApiStillShowsShell', () => {
    const window = loadDashboard({ ajax: failWith(0) });
    start(window);
    const doc = window.document;
    assert.equal(doc.querySelector('#app h1').textContent, 'Print Workflow Lab');
    assert.equal(doc.querySelector('#app .shell-health .health-status').textContent,
      'API unreachable');
    assert.ok(doc.querySelector('#app .shell-main .error-state'), 'the jobs list shows its error');
  });

  it('applicationRegionHoldsTheShellView', () => {
    const window = loadDashboard({ ajax: routedAjax(healthy) });
    const app = start(window);
    assert.ok(app.getView() instanceof window.PrintLab.ShellView);
    assert.ok(app.getView().getChildView('health') instanceof window.PrintLab.HealthView);
  });

  it('leavingTheJobsListStopsItsPolling', () => {
    const ajax = routedAjax(healthy);
    const window = loadDashboard({ ajax });
    const app = start(window);
    const controller = app.controller;
    assert.ok(controller instanceof window.PrintLab.JobsController);

    app.router.navigate('search', { trigger: true });

    assert.equal(controller.timer, null, 'the timer is cleared when the feature ends');
  });

  it('navMarksTheSectionAndTheCurrentPage', () => {
    const window = loadDashboard({ ajax: routedAjax({
      ...healthy,
      'api/jobs/job-1': { body: { id: 'job-1', state: 'COMPLETE', steps: [] } },
      'api/jobs/job-1/documents': { body: [] },
    }) });
    const app = start(window);
    const link = (section) => window.document.querySelector('.shell-nav [data-section="' + section + '"]');

    assert.equal(link('jobs').getAttribute('aria-current'), 'page');
    assert.equal(link('search').getAttribute('aria-current'), null);

    app.router.navigate('jobs/job-1', { trigger: true });
    assert.ok(link('jobs').classList.contains('is-active'), 'a job is inside Jobs');
    assert.equal(link('jobs').getAttribute('aria-current'), null, 'but it is not the list');
    assert.equal(window.document.title, 'Job job-1 · Print Workflow Lab');

    app.router.navigate('search', { trigger: true });
    assert.equal(link('search').getAttribute('aria-current'), 'page');
    assert.ok(!link('jobs').classList.contains('is-active'));
    assert.equal(window.document.title, 'Search · Print Workflow Lab');
  });

  it('jobDetailShowsTheDocumentsTotalFromTheApi', () => {
    const window = loadDashboard({ ajax: routedAjax({
      ...healthy,
      'api/jobs/job-1': { body: { id: 'job-1', state: 'COMPLETE', steps: [] } },
      'api/jobs/job-1/documents': { body: [{ id: 1, jobId: 'job-1', queue: 'standard' }],
        headers: { 'X-Total-Count': '900' } },
    }), url: 'http://localhost/#jobs/job-1' });
    start(window);
    assert.match(window.document.querySelector('.job-detail').textContent,
      /Showing the first 1 of 900 documents/);
  });

  it('healthIsCheckedAgainOnATimer', () => {
    const routes = { ...healthy };
    const ajax = routedAjax(routes);
    const window = loadDashboard({ ajax });
    const timers = [];
    const realSetInterval = window.setInterval.bind(window);
    window.setInterval = (fn, ms) => {
      timers.push({ fn, ms });
      return realSetInterval(() => {}, 1e9);
    };
    start(window);
    const health = timers.find((t) => t.ms === window.PrintLab.HEALTH_POLL_MS);
    assert.ok(health, 'a timer at the health interval');

    routes['api/health'] = { status: 503 };
    health.fn();

    assert.equal(window.document.querySelector('.shell-health .health-status').textContent,
      'API unreachable');
    assert.equal(ajax.calls.filter((c) => c.url === 'api/health').length, 2);
  });
});
