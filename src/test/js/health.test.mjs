import assert from 'node:assert/strict';
import { loadDashboard, respondWith, failWith } from './support/dashboard-dom.mjs';

function renderHealth(window, attrs) {
  const model = new window.PrintLab.HealthModel(attrs);
  const view = new window.PrintLab.HealthView({ model }).render();
  return { model, view };
}

describe('HealthModel and HealthView', () => {
  it('startsAsCheckingWithPendingTone', () => {
    const window = loadDashboard();
    const { view } = renderHealth(window);
    const badge = view.el.querySelector('.health-status');
    assert.equal(badge.textContent, 'Checking API');
    assert.ok(badge.classList.contains('health-pending'));
    assert.equal(view.el.querySelector('.badge'), null, 'not drawn like a job state badge');
  });

  it('rerendersWhenStatusChanges', () => {
    const window = loadDashboard();
    const { model, view } = renderHealth(window);
    model.set({ status: 'UP' });
    const badge = view.el.querySelector('.health-status');
    assert.equal(badge.textContent, 'API up');
    assert.ok(badge.classList.contains('health-ok'));
  });

  it('checkRequestsApiHealthWithRelativeUrl', () => {
    const ajax = respondWith({ status: 'UP', service: 'print-workflow-lab' });
    const window = loadDashboard({ ajax });
    const model = new window.PrintLab.HealthModel();
    model.check();
    assert.equal(ajax.calls.length, 1);
    assert.equal(ajax.calls[0].url, 'api/health');
    assert.equal(model.get('status'), 'UP');
  });

  it('failedCheckShowsUnreachableWithErrorTone', () => {
    const window = loadDashboard({ ajax: failWith(503) });
    const { model, view } = renderHealth(window);
    model.check();
    const badge = view.el.querySelector('.health-status');
    assert.equal(badge.textContent, 'API unreachable');
    assert.ok(badge.classList.contains('health-error'));
  });

  it('rendersValuesAsTextNotHtml', () => {
    const window = loadDashboard();
    const hostile = '<img src=x onerror="alert(1)">';
    const { view } = renderHealth(window, { status: hostile });
    assert.equal(view.el.querySelector('img'), null);
    assert.equal(view.el.querySelector('.health-status').textContent, `API: ${hostile}`);
  });
});
