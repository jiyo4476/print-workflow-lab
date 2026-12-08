/*
 * A document's structure as a tree. StructureView lists nodes; each StructureNodeView shows its
 * children in a nested StructureView while it is expanded, so the tree is built up from the
 * same view at each level. Toggling a node re-renders only that node. Each level draws its
 * nodes a page at a time (STRUCTURE_PAGE_SIZE), with a button for the next page.
 */
(function (root) {
  'use strict';

  const { Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  PrintLab.StructureNodeView = Marionette.View.extend({
    tagName: 'li',
    className: 'node',
    template: _.template(
      '<div class="node-line">' +
        '<% if (hasChildren) { %>' +
        '<button type="button" class="toggle" aria-expanded="<%- expanded %>"' +
        ' aria-label="<%- expanded ? "Collapse" : "Expand" %> <%- label %>">' +
        '<%- expanded ? "▾" : "▸" %></button>' +
        '<% } %>' +
        '<span class="node-label"><%- label %></span> ' +
        '<span class="node-detail"><%- detail %></span>' +
      '</div>' +
      '<div class="region-children"></div>'
    ),
    regions: {
      children: '.region-children',
    },
    triggers: {
      'click .toggle': 'node:toggle',
    },
    templateContext() {
      const expanded = this.isExpanded();
      return {
        label: this.model.get('label') || '',
        detail: this.model.get('detail') || '',
        hasChildren: this.model.children.length > 0,
        expanded,
      };
    },
    onRender() {
      if (this.isExpanded() && this.model.children.length > 0) {
        this.showChildView('children', new PrintLab.StructureView({
          collection: this.model.children,
          defaultExpanded: this.getOption('defaultExpanded') !== false,
        }));
      }
    },
    onNodeToggle() {
      const hadFocus = this.el.contains(this.el.ownerDocument.activeElement);
      this.expanded = !this.isExpanded();
      this.render();
      // Rendering replaced the button. This node's own toggle comes before any child's.
      if (hadFocus) this.el.querySelector('.toggle').focus();
    },
    isExpanded() {
      return this.expanded === undefined ? this.getOption('defaultExpanded') !== false : this.expanded;
    },
  });

  /**
   * One level of the tree. It draws its nodes STRUCTURE_PAGE_SIZE at a time: the view's own
   * collection holds the nodes shown so far, and "Show N more" adds the next page from
   * {@code nodes} (the level's full StructureNodes). A PDF page can hold up to 100,000
   * operators; drawing them all at once froze the page (review 7, M2).
   */
  PrintLab.StructureView = Marionette.CollectionView.extend({
    className: 'structure-level',
    template: _.template(
      '<ul class="structure-tree"></ul>' +
      '<p class="show-more-line"><button type="button" class="show-more"></button></p>'
    ),
    childViewContainer: '.structure-tree',
    childView: PrintLab.StructureNodeView,
    events: {
      'click .show-more': 'showMore',
    },
    childViewOptions() {
      return { defaultExpanded: this.getOption('defaultExpanded') !== false };
    },
    // A function expression, not shorthand: a shorthand method can't be called with new.
    constructor: function StructureView(options) {
      const nodes = options.collection;
      const shown = new PrintLab.StructureNodes(nodes.slice(0, PrintLab.STRUCTURE_PAGE_SIZE));
      Marionette.CollectionView.call(this, _.extend({}, options, { collection: shown, nodes }));
    },
    onRender() {
      this.updateShowMore();
    },
    /** Adds the next page of nodes below those shown. */
    showMore(event) {
      // A nested level's button click bubbles up to every level above it; only its own acts.
      if (event && event.currentTarget.parentNode !== this.ownLine()) return;
      const nodes = this.getOption('nodes');
      const from = this.collection.length;
      const next = nodes.slice(from, from + PrintLab.STRUCTURE_PAGE_SIZE);
      if (next.length === 0) return;
      this.collection.add(next);
      const button = this.updateShowMore();
      // While there is more, focus stays on the button, so Enter shows the next page again.
      // Once the button is gone, focus goes to the first node it added, not to the page.
      if (!button) {
        const first = this.children.findByModel(next[0]);
        first.el.setAttribute('tabindex', '-1');
        first.el.focus();
      }
    },
    /** Sets the button's text, or removes it once every node is shown. Returns the button. */
    updateShowMore() {
      const line = this.ownLine();
      if (!line) return null;
      const total = this.getOption('nodes').length;
      const shown = this.collection.length;
      if (shown >= total) {
        line.remove();
        return null;
      }
      const button = line.querySelector('.show-more');
      const count = Math.min(PrintLab.STRUCTURE_PAGE_SIZE, total - shown);
      button.textContent = 'Show ' + count.toLocaleString('en-US') + ' more (' +
        shown.toLocaleString('en-US') + ' of ' + total.toLocaleString('en-US') + ' shown)';
      return button;
    },
    /** This level's "show more" line, not one of a nested level's. */
    ownLine() {
      return this.el.querySelector(':scope > .show-more-line');
    },
  });

  /** The page around a structure tree: a heading, a note if the file was cut short, the tree. */
  PrintLab.StructurePageView = Marionette.View.extend({
    className: 'structure-page',
    template: _.template(
      '<nav class="breadcrumb" aria-label="Breadcrumb"><a href="#jobs">Jobs</a>' +
        '<% if (jobId) { %><span class="crumb-sep" aria-hidden="true">›</span>' +
        '<a href="<%- jobHref %>"><%- jobId %></a><% } %>' +
        '<span class="crumb-sep" aria-hidden="true">›</span>' +
        '<span aria-current="page">Document <%- id %> structure</span></nav>' +
      '<h2>Structure of document <%- id %>' +
        '<% if (format) { %> <span class="format-tag"><%- format %></span><% } %></h2>' +
      '<p><a href="<%- fileHref %>" target="_blank" rel="noopener">Open the file' +
        '<span class="visually-hidden"> (opens in a new tab)</span></a></p>' +
      '<% if (truncated) { %><p class="muted">Only the first items are shown: the file is larger' +
      ' than the view can list.</p><% } %>' +
      '<% if (collapsed) { %><p class="hint">Large file: the tree starts collapsed. Expand a' +
      ' node to see what is inside.</p><% } %>' +
      '<div class="tree-tools" role="group" aria-label="Tree">' +
        '<button type="button" class="expand-all"<% if (!canExpandAll) { %> disabled' +
        ' aria-describedby="expand-all-note"<% } %>>Expand all</button>' +
        '<button type="button" class="collapse-all">Collapse all</button>' +
        '<% if (!canExpandAll) { %><span id="expand-all-note" class="muted">Expand all is off' +
        ' for more than <%- expandAllLimit %> nodes.</span><% } %>' +
      '</div>' +
      '<div class="region-tree"></div>'
    ),
    events: {
      'click .expand-all': 'expandAll',
      'click .collapse-all': 'collapseAll',
    },
    regions: {
      tree: '.region-tree',
    },
    templateContext() {
      const id = this.getOption('documentId');
      const jobId = this.getOption('jobId') || '';
      return {
        id,
        jobId,
        jobHref: '#jobs/' + encodeURIComponent(jobId),
        fileHref: new PrintLab.Document({ id }).fileUrl(),
        format: String(this.getOption('format') || '').toUpperCase(),
        truncated: this.getOption('truncated'),
        collapsed: !this.expandedByDefault(),
        canExpandAll: this.nodeCount() <= PrintLab.EXPAND_ALL_NODE_LIMIT,
        expandAllLimit: PrintLab.EXPAND_ALL_NODE_LIMIT.toLocaleString('en-US'),
      };
    },
    nodeCount() {
      if (this.count === undefined) {
        this.count = PrintLab.countStructureNodes(this.getOption('roots'));
      }
      return this.count;
    },
    /** A tree with more than AUTO_EXPAND_NODE_LIMIT nodes starts collapsed. */
    expandedByDefault() {
      return this.nodeCount() <= PrintLab.AUTO_EXPAND_NODE_LIMIT;
    },
    onRender() {
      this.showTree(this.expandedByDefault());
    },
    /** Draws the tree again with every node open or every node closed. */
    showTree(expanded) {
      this.showChildView('tree', new PrintLab.StructureView({
        collection: this.getOption('roots'),
        defaultExpanded: expanded,
      }));
    },
    expandAll() {
      if (this.nodeCount() <= PrintLab.EXPAND_ALL_NODE_LIMIT) this.showTree(true);
    },
    collapseAll() {
      this.showTree(false);
    },
  });
})(window);
