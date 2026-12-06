// Every value in a template must go through <%- %> (escaped). <%= %> inserts raw HTML, which
// would let a scraped value such as a customer name inject markup into the dashboard.
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { loadDashboard } from './support/dashboard-dom.mjs';

const jsDir = fileURLToPath(new URL('../../main/webapp/js/', import.meta.url));

function jsFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) return jsFiles(path);
    return entry.name.endsWith('.js') ? [path] : [];
  });
}

// A value that would run script if it reached innerHTML.
const HOSTILE = '<img src=x onerror="window.pwned=1">';

describe('template safety', () => {
  it('noUnescapedTemplateTagsInSource', () => {
    const files = jsFiles(jsDir);
    assert.ok(files.length > 0, 'expected dashboard sources under src/main/webapp/js');
    const offenders = files.filter((file) => readFileSync(file, 'utf8').includes('<%='));
    assert.deepEqual(offenders, [], 'use <%- %> instead of <%= %>');
  });

  it('rendersValuesAsTextNotHtml', () => {
    const window = loadDashboard();
    const { JobCollection, JobsListView, Job, StepCollection, JobDetailView,
      JobDocumentCollection, DocumentsView, StructureView, ErrorView } = window.PrintLab;
    const job = new Job({
      id: HOSTILE,
      state: HOSTILE,
      phase: HOSTILE,
      currentStep: HOSTILE,
      errorMessage: HOSTILE,
      properties: { name: HOSTILE },
      steps: [{ name: HOSTILE, outcome: HOSTILE }],
    });
    const docs = new JobDocumentCollection([{ id: 1, jobId: HOSTILE, queue: HOSTILE,
      properties: { name: HOSTILE, accountNumber: HOSTILE, zip: HOSTILE } }],
    { jobId: 'job-1' });

    const views = [
      new JobsListView({ collection: new JobCollection([job]) }),
      new JobDetailView({ model: job, documents: docs, steps: new StepCollection(job.get('steps')) }),
      new DocumentsView({ collection: docs }),
      new StructureView({ collection: new window.PrintLab.StructureNodes([
        { label: HOSTILE, detail: HOSTILE }]) }),
      new ErrorView({ message: HOSTILE }),
      new window.PrintLab.JobsPageView({ collection: new JobCollection([job]),
        statusModel: new window.Backbone.Model({ updatedAt: new Date(0), error: HOSTILE }) }),
      new window.PrintLab.StructurePageView({ documentId: HOSTILE, jobId: HOSTILE, format: HOSTILE,
        roots: new window.PrintLab.StructureNodes(), truncated: false }),
    ];
    for (const view of views) {
      view.render();
      assert.equal(view.el.querySelector('img'), null, view.constructor.name);
      assert.equal(window.pwned, undefined, view.constructor.name);
    }
    assert.match(views[0].el.textContent, /<img src=x/);
  });

  // Review 7, test gap 1: the search, reprint bar, job actions and health views, and a
  // document row's checkbox, which puts the document id in attributes.
  it('actionSearchAndHealthViewsRenderValuesAsText', () => {
    const window = loadDashboard();
    const { Backbone, PrintLab } = window;
    const selection = new Backbone.Model({ ids: [HOSTILE], jobId: HOSTILE });
    const actionState = new Backbone.Model({
      message: HOSTILE, error: HOSTILE, stale: HOSTILE,
    });
    const reprintState = new Backbone.Model({ errorFrom: 'reprint', error: HOSTILE });
    const docs = new PrintLab.DocumentCollection([{ id: HOSTILE, jobId: HOSTILE, queue: HOSTILE,
      properties: { name: HOSTILE, accountNumber: HOSTILE, zip: HOSTILE } }]);

    const cases = [
      ['SearchView', new PrintLab.SearchView({
        model: new PrintLab.SearchPage({ criteria: { property: HOSTILE, value: HOSTILE },
          total: 1 }),
        documents: docs, selection, actionState,
      })],
      ['SearchView with an error', new PrintLab.SearchView({
        model: new PrintLab.SearchPage({ criteria: { queue: HOSTILE }, error: HOSTILE }),
        documents: docs,
      })],
      ['ReprintBarView', new PrintLab.ReprintBarView({
        model: reprintState, selection, manyJobs: true,
      })],
      ['JobActionsView', new PrintLab.JobActionsView({
        model: actionState, job: new PrintLab.Job({ id: HOSTILE, state: 'ERROR' }),
      })],
      ['HealthView', new PrintLab.HealthView({
        model: new PrintLab.HealthModel({ status: HOSTILE }),
      })],
      ['DocumentListView', new PrintLab.DocumentListView({
        collection: docs, selection: new Backbone.Model({ ids: [], jobId: null }), actionState,
      })],
    ];
    for (const [name, view] of cases) {
      view.render();
      assert.equal(view.el.querySelector('img'), null, name);
      assert.equal(window.pwned, undefined, name);
    }

    const text = (name) => cases.find(([n]) => n === name)[1].el.textContent;
    assert.match(text('ReprintBarView'), /job <img src=x/, 'the job id in the note is text');
    assert.match(text('JobActionsView'), /<img src=x/);
    assert.match(text('HealthView'), /API: <img src=x/);
    assert.match(text('SearchView with an error'), /<img src=x/);
    const search = cases[0][1].el;
    assert.equal(search.querySelector('input[name="value"]').value, HOSTILE,
      'the search value is an attribute value, not markup');
    const box = cases.at(-1)[1].el.querySelector('.select-document');
    assert.equal(box.getAttribute('value'), HOSTILE);
    assert.match(box.getAttribute('aria-label'), /<img src=x/);
  });
});
