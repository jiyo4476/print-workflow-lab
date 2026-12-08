import assert from 'node:assert/strict';
import sinon from 'sinon';
import { deferredAjax, failWith, loadDashboard, routedAjax } from './support/dashboard-dom.mjs';

function job(id, state, extra = {}) {
  return { id, state, phase: 'PRINT', currentStep: 'write-output', documentCount: 3, ...extra };
}

function renderList(window, collection, selectedId) {
  const view = new window.PrintLab.JobsListView({ collection, selectedId });
  view.render();
  return view;
}

describe('jobs', () => {
  it('listRendersOneRowPerJobWithStateBadge', () => {
    const window = loadDashboard();
    const { JobCollection, JobsListView } = window.PrintLab;
    const jobs = new JobCollection([job('job-1', 'COMPLETE'), job('job-2', 'ERROR')]);

    const view = renderList(window, jobs);

    const rows = view.el.querySelectorAll('.job-row');
    assert.equal(rows.length, 2);
    assert.equal(rows[0].querySelector('.badge').textContent, 'COMPLETE');
    assert.ok(rows[0].querySelector('.badge-ok'));
    assert.ok(rows[1].querySelector('.badge-error'), 'a failed job is red');
    assert.equal(rows[1].querySelector('.job-link').getAttribute('href'), '#jobs/job-2');
    assert.ok(view instanceof JobsListView);
  });

  it('refreshRedrawsAJobThatChanged', () => {
    const window = loadDashboard();
    const jobs = new window.PrintLab.JobCollection([job('job-1', 'PROCESSING')]);
    const view = renderList(window, jobs, 'job-1');

    jobs.set([job('job-1', 'ERROR')]);

    const row = view.el.querySelector('.job-row');
    assert.equal(row.querySelector('.badge').textContent, 'ERROR', 'the new state shows');
    assert.ok(row.querySelector('.badge-error'), 'and the job turns red');
    assert.ok(row.classList.contains('is-selected'), 'it stays selected');
  });

  it('redrawnRowKeepsASelectionMadeAfterItWasBuilt', () => {
    const window = loadDashboard();
    const jobs = new window.PrintLab.JobCollection([job('job-1', 'PROCESSING')]);
    const view = renderList(window, jobs);
    view.setSelected('job-1');

    jobs.set([job('job-1', 'COMPLETE')]);

    assert.ok(view.el.querySelector('.job-row').classList.contains('is-selected'));
  });

  it('redrawnRowKeepsKeyboardFocus', () => {
    const window = loadDashboard();
    const jobs = new window.PrintLab.JobCollection([job('job-1', 'PROCESSING')]);
    const view = renderList(window, jobs);
    window.document.body.appendChild(view.el);
    view.el.querySelector('.job-link').focus();

    jobs.set([job('job-1', 'COMPLETE')]);

    assert.equal(view.el.querySelector('.badge').textContent, 'COMPLETE');
    assert.equal(window.document.activeElement, view.el.querySelector('.job-link'));
  });

  it('emptyListShowsEmptyView', () => {
    const window = loadDashboard();
    const view = renderList(window, new window.PrintLab.JobCollection());

    assert.equal(view.el.querySelectorAll('.job-row').length, 0);
    assert.match(view.el.querySelector('.empty-row').textContent, /No jobs yet/);
  });

  it('selectingARowNavigatesToJobDetail', () => {
    const window = loadDashboard();
    const jobs = new window.PrintLab.JobCollection([job('job-1', 'COMPLETE'),
      job('job-2', 'ERROR')]);
    const view = renderList(window, jobs);
    const selected = [];
    view.on('job:select', (row) => selected.push(row.model.id));

    view.el.querySelectorAll('.job-link')[1].click();

    assert.deepEqual(selected, ['job-2']);
  });

  it('refreshAbortsPreviousRequest', () => {
    const window = loadDashboard();
    const ajax = deferredAjax();
    window.Backbone.ajax = ajax;
    const clock = sinon.useFakeTimers();
    try {
      const controller = new window.PrintLab.JobsController({ timers: clock });
      const loaded = sinon.spy();
      controller.on('loaded', loaded);

      controller.refresh();
      controller.refresh();

      assert.equal(ajax.requests.length, 2);
      assert.equal(ajax.requests[0].aborted, true, 'the older request is aborted');
      assert.equal(ajax.requests[1].aborted, false);

      ajax.requests[1].respond([job('job-9', 'COMPLETE')]);
      assert.equal(loaded.callCount, 1, 'only the newest request loads the list');
      assert.equal(controller.jobs.first().id, 'job-9');
    } finally {
      clock.restore();
    }
  });

  it('refreshKeepsSelectedJob', () => {
    const window = loadDashboard();
    const ajax = deferredAjax();
    window.Backbone.ajax = ajax;
    const clock = sinon.useFakeTimers();
    try {
      const controller = new window.PrintLab.JobsController({ timers: clock });
      const view = renderList(window, controller.jobs);
      view.setSelected('job-2');
      controller.refresh();
      ajax.requests[0].respond([job('job-1', 'COMPLETE'), job('job-2', 'PROCESSING')]);

      controller.refresh();
      ajax.requests[1].respond([job('job-1', 'COMPLETE'), job('job-2', 'COMPLETE')]);

      const selected = view.el.querySelectorAll('.is-selected');
      assert.equal(selected.length, 1);
      assert.equal(selected[0].querySelector('.job-link').textContent, 'job-2');
    } finally {
      clock.restore();
    }
  });

  it('aLateResponseCannotOverwriteTheNewerJobsList', () => {
    const ajax = deferredAjax();
    const window = loadDashboard({ ajax });
    const controller = new window.PrintLab.JobsController();
    const view = renderList(window, controller.jobs);
    const loaded = sinon.spy();
    controller.on('loaded', loaded);

    controller.refresh();
    controller.refresh();
    ajax.requests[1].respond([job('job-1', 'COMPLETE')]);
    // Deliver the first callback even though the transport was already asked to abort it.
    ajax.requests[0].options.success([job('job-1', 'PROCESSING')]);

    assert.equal(loaded.callCount, 1);
    assert.equal(controller.jobs.first().get('state'), 'COMPLETE');
    assert.equal(view.el.querySelector('.badge').textContent, 'COMPLETE');
  });

  it('pollingStopsWhenControllerIsDestroyed', () => {
    const window = loadDashboard();
    const ajax = deferredAjax();
    window.Backbone.ajax = ajax;
    const clock = sinon.useFakeTimers();
    try {
      const controller = new window.PrintLab.JobsController({ timers: clock, pollMs: 5000 });
      controller.start();
      assert.equal(ajax.requests.length, 1);
      ajax.requests[0].respond([]);

      clock.tick(5000);
      assert.equal(ajax.requests.length, 2, 'a refresh 5 seconds after each answer');

      controller.destroy();
      clock.tick(60000);
      assert.equal(ajax.requests.length, 2, 'no requests after teardown');
    } finally {
      clock.restore();
    }
  });
});

describe('jobs polling', () => {
  it('aPollSlowerThanTheIntervalIsLetFinishAndTheNextWaitsForIt', () => {
    const window = loadDashboard();
    const ajax = deferredAjax();
    window.Backbone.ajax = ajax;
    const clock = sinon.useFakeTimers();
    try {
      const controller = new window.PrintLab.JobsController({ timers: clock, pollMs: 5000 });
      const loaded = sinon.spy();
      controller.on('loaded', loaded);
      controller.start();

      clock.tick(60000);
      assert.equal(ajax.requests.length, 1, 'no new poll while one is still waiting');
      assert.equal(ajax.requests[0].aborted, false, 'the slow poll is not cancelled');

      ajax.requests[0].respond([job('job-1', 'COMPLETE')]);
      assert.equal(loaded.callCount, 1, 'the slow answer still loads the list');

      clock.tick(4999);
      assert.equal(ajax.requests.length, 1);
      clock.tick(1);
      assert.equal(ajax.requests.length, 2, 'the next poll comes pollMs after the answer');
      controller.destroy();
    } finally {
      clock.restore();
    }
  });

  it('aFailedPollIsTriedAgainAfterTheInterval', () => {
    const window = loadDashboard();
    const ajax = deferredAjax();
    window.Backbone.ajax = ajax;
    const clock = sinon.useFakeTimers();
    try {
      const controller = new window.PrintLab.JobsController({ timers: clock, pollMs: 5000 });
      const failed = sinon.spy();
      controller.on('error', failed);
      controller.start();

      ajax.requests[0].fail(503);
      assert.equal(failed.callCount, 1);
      clock.tick(5000);
      assert.equal(ajax.requests.length, 2, 'polling goes on after a failure');
      controller.destroy();
      clock.tick(60000);
      assert.equal(ajax.requests.length, 2, 'and stops at teardown');
    } finally {
      clock.restore();
    }
  });

  it('aManualRefreshRestartsTheIntervalFromItsAnswer', () => {
    const window = loadDashboard();
    const ajax = deferredAjax();
    window.Backbone.ajax = ajax;
    const clock = sinon.useFakeTimers();
    try {
      const controller = new window.PrintLab.JobsController({ timers: clock, pollMs: 5000 });
      controller.start();
      ajax.requests[0].respond([]);
      clock.tick(3000);

      controller.refresh();
      ajax.requests[1].respond([]);
      clock.tick(4999);
      assert.equal(ajax.requests.length, 2, 'the old timer was replaced, not kept');
      clock.tick(1);
      assert.equal(ajax.requests.length, 3);
      controller.destroy();
    } finally {
      clock.restore();
    }
  });
});

describe('jobs page', () => {
  function startOnJobs(routes) {
    const ajax = routedAjax(routes);
    const window = loadDashboard({ ajax });
    const app = new window.PrintLab.DashboardApp();
    app.start();
    const main = () => window.document.querySelector('#app .shell-main');
    return { window, app, main };
  }

  function healthyRoutes() {
    return {
      'api/health': { body: { status: 'UP' } },
      'api/jobs': { body: [job('job-1', 'COMPLETE'), job('job-2', 'ERROR')] },
    };
  }

  it('failedRefreshKeepsTheListAndShowsAStaleBanner', () => {
    const routes = healthyRoutes();
    const { app, main } = startOnJobs(routes);
    assert.match(main().querySelector('.jobs-updated').textContent, /Updated \d\d:\d\d:\d\d/);

    routes['api/jobs'] = { status: 503 };
    app.controller.refresh();

    assert.equal(main().querySelectorAll('.job-row').length, 2, 'the list stays on screen');
    assert.equal(main().querySelector('.error-state'), null, 'no error page');
    const banner = main().querySelector('.stale-banner');
    assert.match(banner.textContent, /HTTP 503/);
    assert.match(banner.textContent, /Showing the list from \d\d:\d\d:\d\d/);
    assert.equal(banner.getAttribute('role'), 'alert');
  });

  it('retryOnTheStaleBannerClearsItWhenTheRefreshWorks', () => {
    const routes = healthyRoutes();
    const { window, app, main } = startOnJobs(routes);
    routes['api/jobs'] = { status: 503 };
    app.controller.refresh();
    routes['api/jobs'] = { body: [job('job-1', 'COMPLETE')] };

    const retry = main().querySelector('.stale-banner .retry');
    retry.focus();
    retry.click();

    assert.equal(main().querySelector('.stale-banner'), null);
    assert.equal(main().querySelectorAll('.job-row').length, 1);
    assert.equal(window.document.activeElement, main().querySelector('.jobs-status'),
      'focus stays in the status line when the Retry button goes');
  });

  it('refreshesNeverMoveFocus', () => {
    const routes = healthyRoutes();
    const { window, app, main } = startOnJobs(routes);
    const link = main().querySelectorAll('.job-link')[1];
    link.focus();

    routes['api/jobs'] = { status: 503 };
    app.controller.refresh();
    assert.equal(window.document.activeElement, link, 'a failed refresh leaves focus alone');

    routes['api/jobs'] = healthyRoutes()['api/jobs'];
    app.controller.refresh();
    assert.equal(window.document.activeElement, link, 'a good refresh leaves focus alone');
  });

  it('errorPageIsNotRedrawnOnEachFailedPoll', () => {
    const window = loadDashboard({ ajax: failWith(503) });
    const app = new window.PrintLab.DashboardApp();
    app.start();
    const errorView = app.mainView();
    assert.ok(errorView instanceof window.PrintLab.ErrorView, 'a failed first load is an error page');

    app.controller.refresh();

    assert.equal(app.mainView(), errorView);
  });

  it('listHasAHeadingAndTheJobsPageTitle', () => {
    const { window, main } = startOnJobs(healthyRoutes());
    assert.equal(main().querySelector('h2').textContent, 'Jobs');
    assert.equal(window.document.title, 'Jobs · Print Workflow Lab');
  });

  it('rowsShowWhenEachJobStarted', () => {
    const window = loadDashboard();
    const { formatStarted, JobCollection } = window.PrintLab;
    const now = new window.Date(2026, 11, 2, 16, 0, 0);
    assert.equal(formatStarted(new window.Date(2026, 11, 2, 9, 5, 7).toISOString(), now), '09:05:07',
      'today: the time');
    assert.equal(formatStarted(new window.Date(2026, 10, 30, 23, 4).toISOString(), now),
      '2026-11-30 23:04', 'another day: the date too');
    assert.equal(formatStarted(null, now), '');

    const view = renderList(window, new JobCollection([
      job('job-1', 'COMPLETE', { createdAt: '2026-01-01T00:00:00Z' })]));
    assert.equal(view.el.querySelector('.job-row time').getAttribute('datetime'),
      '2026-01-01T00:00:00Z');
    assert.equal(view.el.querySelector('.job-row .num').textContent, '3');
  });

  it('clickingAnywhereOnARowSelectsTheJob', () => {
    const window = loadDashboard();
    const view = renderList(window, new window.PrintLab.JobCollection([job('job-1', 'COMPLETE'),
      job('job-2', 'ERROR')]));
    const selected = [];
    view.on('job:select', (row) => selected.push(row.model.id));

    view.el.querySelectorAll('.job-row')[1].querySelector('td:nth-child(4)').click();
    view.el.querySelectorAll('.job-link')[0].click();

    assert.deepEqual(selected, ['job-2', 'job-1'], 'one select per click, link or row');
  });

  it('failedFilterListsOnlyErrorJobs', () => {
    const routes = { 'api/health': { body: { status: 'UP' } }, 'api/jobs': { body: [] } };
    const ajax = routedAjax(routes);
    const window = loadDashboard({ ajax, url: 'http://localhost/#jobs?state=ERROR' });
    new window.PrintLab.DashboardApp().start();
    const main = window.document.querySelector('#app .shell-main');

    assert.ok(ajax.calls.some((c) => /^api\/jobs\?state=ERROR&/.test(c.url)), 'asks the API');
    assert.equal(main.querySelector('.job-filter [aria-current="page"]').textContent, 'Failed');
    assert.match(main.querySelector('.empty-row').textContent, /No failed jobs/);
    assert.equal(window.document.title, 'Failed jobs · Print Workflow Lab');
    assert.equal(window.document.querySelector('.shell-nav [data-section="jobs"]')
      .getAttribute('aria-current'), null, 'the nav link is #jobs, which is not this page');
  });
});
