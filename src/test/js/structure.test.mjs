import assert from 'node:assert/strict';
import { loadDashboard, routedAjax } from './support/dashboard-dom.mjs';

// Structured fields in order: a document (BDT..EDT) holding a group (BNG..ENG) holding a page
// (BPG..EPG) with one PGD field. The middle byte of each type id is A8 for a Begin, A9 for an End.
const afpFields = [
  { type: 'BDT', typeId: 'D3A8A8', offset: 0, dataLength: 3 },
  { type: 'BNG', typeId: 'D3A8AD', offset: 11, dataLength: 4 },
  { type: 'BPG', typeId: 'D3A8AF', offset: 25, dataLength: 4 },
  { type: 'PGD', typeId: 'D3A6AF', offset: 39, dataLength: 12 },
  { type: 'EPG', typeId: 'D3A9AF', offset: 61, dataLength: 0 },
  { type: 'ENG', typeId: 'D3A9AD', offset: 71, dataLength: 0 },
  { type: 'EDT', typeId: 'D3A9A8', offset: 81, dataLength: 0 },
];

describe('structure', () => {
  it('rendersNestedAfpGroupsAndPdfObjects', () => {
    const window = loadDashboard();
    const { roots } = window.PrintLab.buildStructure({
      format: 'afp', fields: afpFields, truncated: false,
    });

    assert.equal(roots.length, 1);
    const document = roots.first();
    assert.equal(document.get('label'), 'BDT');
    const group = document.children.first();
    assert.equal(group.get('label'), 'BNG');
    const page = group.children.first();
    assert.equal(page.get('label'), 'BPG');
    assert.equal(page.children.first().get('label'), 'PGD');
    assert.equal(group.children.length, 1, 'the End fields close their groups');

    const pdf = window.PrintLab.buildStructure({
      format: 'pdf',
      pages: [{ number: 1, operators: [
        { offset: 0, operator: 'BT', operands: 0 },
        { offset: 5, operator: 'Tf', operands: 2 },
      ] }],
      truncated: true,
    });
    assert.equal(pdf.truncated, true);
    const pdfPage = pdf.roots.first();
    assert.equal(pdfPage.get('label'), 'Page 1');
    // Spread into this realm's array: pluck returns one from the window, which strict equal rejects.
    assert.deepEqual([...pdfPage.children.pluck('label')], ['BT', 'Tf']);
  });

  it('collapsingANodeHidesItsChildren', () => {
    const window = loadDashboard();
    const { roots } = window.PrintLab.buildStructure({ format: 'afp', fields: afpFields });
    const view = new window.PrintLab.StructureView({ collection: roots });
    view.render();
    assert.equal(view.el.querySelectorAll('.node').length, 4, 'every node shows when expanded');

    view.el.querySelector('.toggle').click();

    assert.equal(view.el.querySelectorAll('.node').length, 1, 'only the document is left');
    assert.equal(view.el.querySelector('.toggle').getAttribute('aria-expanded'), 'false');

    view.el.querySelector('.toggle').click();
    assert.equal(view.el.querySelectorAll('.node').length, 4, 'expanding shows them again');
  });

  it('togglingANodeKeepsFocusOnItsToggle', () => {
    const window = loadDashboard();
    const { roots } = window.PrintLab.buildStructure({ format: 'afp', fields: afpFields });
    const view = new window.PrintLab.StructureView({ collection: roots });
    view.render();
    window.document.body.appendChild(view.el);
    view.el.querySelector('.toggle').focus();

    view.el.querySelector('.toggle').click();

    const toggle = view.el.querySelector('.toggle');
    assert.equal(toggle.getAttribute('aria-expanded'), 'false');
    assert.equal(window.document.activeElement, toggle, 'focus is not dropped on the page');
  });

  it('structureViewLoadsTheEndpointAndShowsTheTree', () => {
    const ajax = routedAjax({
      'api/health': { body: { status: 'UP' } },
      'api/documents/7/structure': { body: { format: 'afp', fields: afpFields, truncated: true } },
    });
    const window = loadDashboard({ ajax, url: 'http://localhost/#documents/7/structure' });
    new window.PrintLab.DashboardApp().start();

    const main = window.document.querySelector('#app .shell-main');
    assert.match(main.querySelector('h2').textContent, /document 7/);
    assert.equal(main.querySelectorAll('.node').length, 4);
    assert.match(main.querySelector('.muted').textContent, /Only the first items/);
  });

  it('largeTreesStartCollapsedAndSaySo', () => {
    const window = loadDashboard();
    const { PrintLab } = window;
    const roots = new PrintLab.StructureNodes();
    for (let i = 0; i < 1001; i += 1) {
      const parent = new PrintLab.StructureNode({ label: 'R' + i });
      parent.children.add(new PrintLab.StructureNode({ label: 'C' + i }));
      roots.add(parent);
    }
    assert.equal(PrintLab.countStructureNodes(roots), 2002, 'counts every level');

    const page = new PrintLab.StructurePageView({ documentId: '7', roots, truncated: false });
    page.render();

    assert.equal(page.el.querySelectorAll('.node').length, PrintLab.STRUCTURE_PAGE_SIZE,
      'only the roots show at first, one page of them');
    assert.equal(page.el.querySelector('.toggle').getAttribute('aria-expanded'), 'false');
    assert.match(page.el.querySelector('.hint').textContent, /starts collapsed/);
  });

  it('smallTreesStartExpanded', () => {
    const window = loadDashboard();
    const { roots } = window.PrintLab.buildStructure({ format: 'afp', fields: afpFields });
    const page = new window.PrintLab.StructurePageView({ documentId: '7', roots, truncated: false });
    page.render();

    assert.equal(page.el.querySelectorAll('.node').length, 4);
    assert.equal(page.el.querySelector('.hint'), null);
  });

  it('structurePageLinksBackToItsJobAndNamesTheFormat', () => {
    const ajax = routedAjax({
      'api/health': { body: { status: 'UP' } },
      'api/documents/7/structure': { body: { format: 'afp', fields: afpFields } },
    });
    const window = loadDashboard({ ajax,
      url: 'http://localhost/#documents/7/structure?job=job%201' });
    new window.PrintLab.DashboardApp().start();

    const main = window.document.querySelector('#app .shell-main');
    const links = [...main.querySelectorAll('.breadcrumb a')].map((a) => a.getAttribute('href'));
    assert.deepEqual(links, ['#jobs', '#jobs/job%201']);
    assert.match(main.querySelector('h2 .format-tag').textContent, /AFP/);
    assert.equal(window.document.title, 'Document 7 structure · Print Workflow Lab');
  });

  it('togglesNameTheNodeTheyOpenOrClose', () => {
    const window = loadDashboard();
    const { roots } = window.PrintLab.buildStructure({ format: 'afp', fields: afpFields });
    const view = new window.PrintLab.StructureView({ collection: roots });
    view.render();

    assert.equal(view.el.querySelector('.toggle').getAttribute('aria-label'), 'Collapse BDT');
    view.el.querySelector('.toggle').click();
    assert.equal(view.el.querySelector('.toggle').getAttribute('aria-label'), 'Expand BDT');
  });

  it('expandAllAndCollapseAllOpenAndCloseEveryNode', () => {
    const window = loadDashboard();
    const { roots } = window.PrintLab.buildStructure({ format: 'afp', fields: afpFields });
    const page = new window.PrintLab.StructurePageView({ documentId: '7', roots, truncated: false });
    page.render();
    assert.equal(page.el.querySelectorAll('.node').length, 4);

    page.el.querySelector('.collapse-all').click();
    assert.equal(page.el.querySelectorAll('.node').length, 1, 'only the root is left');

    page.el.querySelector('.expand-all').click();
    assert.equal(page.el.querySelectorAll('.node').length, 4);
  });

  it('expandAllLimitIs5000', () => {
    assert.equal(loadDashboard().PrintLab.EXPAND_ALL_NODE_LIMIT, 5000);
  });

  it('structurePageSizeIs500', () => {
    assert.equal(loadDashboard().PrintLab.STRUCTURE_PAGE_SIZE, 500);
  });

  // One PDF page with 20,000 operators: opening it must not draw them all (review 7, M2).
  function pageWithOperators(PrintLab, count) {
    const page = new PrintLab.StructureNode({ label: 'Page 1' });
    const ops = [];
    for (let i = 0; i < count; i += 1) ops.push({ label: 'op' + i });
    page.children.add(ops);
    const roots = new PrintLab.StructureNodes();
    roots.add(page);
    return roots;
  }

  it('openingANodeWithManyChildrenDrawsOnePageAndOffersMore', () => {
    const window = loadDashboard();
    const { PrintLab } = window;
    PrintLab.STRUCTURE_PAGE_SIZE = 50;
    const roots = pageWithOperators(PrintLab, 20000);
    const page = new PrintLab.StructurePageView({ documentId: '7', roots, truncated: false });
    page.render();
    window.document.body.appendChild(page.el);

    page.el.querySelector('.toggle').click();

    assert.equal(page.el.querySelectorAll('.node .node').length, 50, 'only the first page is drawn');
    const more = page.el.querySelector('.node .show-more');
    assert.ok(more, 'a button offers the next page');
    assert.equal(more.tagName, 'BUTTON');
    assert.match(more.textContent, /Show 50 more/);
    assert.match(more.textContent, /50 of 20,000/);

    more.focus();
    more.click();

    const labels = [...page.el.querySelectorAll('.node .node .node-label')].map((l) => l.textContent);
    assert.equal(labels.length, 100, 'the next page is added below the first');
    assert.equal(labels[50], 'op50');
    assert.equal(page.el.querySelector('.node .show-more'), more, 'the same button stays');
    assert.equal(window.document.activeElement, more, 'focus stays on the button');
    assert.match(more.textContent, /100 of 20,000/);
  });

  it('showingTheLastPageRemovesTheButtonAndFocusesTheFirstNewNode', () => {
    const window = loadDashboard();
    const { PrintLab } = window;
    PrintLab.STRUCTURE_PAGE_SIZE = 3;
    const roots = pageWithOperators(PrintLab, 5);
    const view = new PrintLab.StructureView({ collection: roots });
    view.render();
    window.document.body.appendChild(view.el);

    const more = view.el.querySelector('.show-more');
    assert.match(more.textContent, /Show 2 more/, 'the last page offers only what is left');
    more.focus();
    more.click();

    assert.equal(view.el.querySelectorAll('.node .node').length, 5);
    assert.equal(view.el.querySelector('.show-more'), null, 'nothing more to show');
    const focused = window.document.activeElement;
    assert.equal(focused.querySelector('.node-label').textContent, 'op3',
      'focus moves to the first node the button added, not to the page');
  });

  it('rootsArePagedToo', () => {
    const window = loadDashboard();
    const { PrintLab } = window;
    PrintLab.STRUCTURE_PAGE_SIZE = 10;
    const roots = new PrintLab.StructureNodes();
    for (let i = 0; i < 25; i += 1) roots.add(new PrintLab.StructureNode({ label: 'N' + i }));
    const view = new PrintLab.StructureView({ collection: roots });
    view.render();

    assert.equal(view.el.querySelectorAll('.node').length, 10);
    view.el.querySelector('.show-more').click();
    view.el.querySelector('.show-more').click();
    assert.equal(view.el.querySelectorAll('.node').length, 25);
  });

  it('showingMoreOfANestedNodeLeavesTheLevelsAboveAlone', () => {
    const window = loadDashboard();
    const { PrintLab } = window;
    PrintLab.STRUCTURE_PAGE_SIZE = 2;
    const roots = new PrintLab.StructureNodes();
    for (let i = 0; i < 3; i += 1) {
      const node = new PrintLab.StructureNode({ label: 'R' + i });
      node.children.add([{ label: 'C1' }, { label: 'C2' }, { label: 'C3' }]);
      roots.add(node);
    }
    const view = new PrintLab.StructureView({ collection: roots });
    view.render();

    view.el.querySelector('.node .show-more').click();

    assert.equal(view.el.querySelectorAll(':scope > .structure-tree > .node').length, 2,
      'the roots still show one page');
    assert.equal(view.el.querySelectorAll('.node .node').length, 2 + 3, 'only R0 shows more');
  });

  it('expandAllIsOffForHugeTrees', () => {
    const window = loadDashboard();
    const { PrintLab } = window;
    // A low limit keeps the tree small: rendering 5,000 nodes in jsdom is too slow for CI.
    PrintLab.EXPAND_ALL_NODE_LIMIT = 3;
    const roots = new PrintLab.StructureNodes();
    for (let i = 0; i < 4; i += 1) {
      roots.add(new PrintLab.StructureNode({ label: 'N' + i }));
    }
    const page = new PrintLab.StructurePageView({ documentId: '7', roots, truncated: false });
    page.render();

    const button = page.el.querySelector('.expand-all');
    assert.equal(button.disabled, true);
    assert.match(page.el.querySelector('#' + button.getAttribute('aria-describedby')).textContent,
      /more than 3 nodes/);
  });
});
