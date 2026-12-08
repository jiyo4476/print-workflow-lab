/*
 * Documents: one row per document (file and structure links), a plain table for search results,
 * and a table with queue tabs for a job. Switching a tab filters the rows that are already
 * loaded; it does not fetch again. Inside a job every row is that job, so its table has no Job
 * column (showJob: false).
 *
 * Given `selection` and `actionState` (the ActionsController's), rows have a checkbox, and
 * ticking one triggers 'document:toggle' with the document and whether it is now ticked.
 */
(function (root) {
  'use strict';

  const { Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  /** The header row; the last column holds the Structure links. */
  const HEADER =
    '<thead><tr><% if (selectable) { %><th><span class="visually-hidden">Select</span></th>' +
    '<% } %><th>Document</th><% if (showJob) { %><th>Job</th><% } %><th>Queue</th>' +
    '<th>Account</th><th>Name</th><th>Zip</th>' +
    '<th><span class="visually-hidden">Structure</span></th></tr></thead>';

  PrintLab.DocumentRowView = Marionette.View.extend({
    tagName: 'tr',
    className: 'document-row',
    template: _.template(
      '<% if (selectable) { %><td><input type="checkbox" class="select-document"' +
        ' value="<%- id %>" aria-label="Select document <%- id %>"></td><% } %>' +
      '<td><a href="<%- fileHref %>" target="_blank" rel="noopener">#<%- id %>' +
        '<span class="visually-hidden"> (opens in a new tab)</span></a></td>' +
      '<% if (showJob) { %><td><a href="<%- jobHref %>"><%- jobId %></a></td><% } %>' +
      '<td><%- queue %></td>' +
      '<td><%- accountNumber %></td>' +
      '<td><%- name %></td>' +
      '<td><%- zip %></td>' +
      '<td><a href="<%- structureHref %>">Structure' +
        '<span class="visually-hidden"> of document <%- id %></span></a></td>'
    ),
    templateContext() {
      const doc = this.model;
      const props = doc.get('properties') || {};
      return {
        id: doc.id,
        selectable: Boolean(this.getOption('selection')),
        showJob: this.getOption('showJob') !== false,
        fileHref: doc.fileUrl(),
        structureHref: doc.structureHref(),
        jobId: doc.get('jobId') || '',
        jobHref: '#jobs/' + encodeURIComponent(doc.get('jobId') || ''),
        queue: doc.get('queue') || '',
        accountNumber: props.accountNumber || '',
        name: props.name || '',
        zip: props.zip || '',
      };
    },
    events: {
      'change .select-document': 'tick',
    },
    initialize(options) {
      if (!options.selection) return;
      this.listenTo(options.selection, 'change', this.showSelected);
      this.listenTo(options.actionState, 'change:busy', this.showSelected);
    },
    onRender() {
      this.showSelected();
    },
    /** Updates the checkbox in place, so it keeps the focus. */
    showSelected() {
      const box = this.el.querySelector('.select-document');
      if (!box) return;
      const { ids, jobId } = this.getOption('selection').toJSON();
      const otherJob = Boolean(jobId) && this.model.get('jobId') !== jobId;
      box.checked = ids.includes(this.model.id);
      box.disabled = otherJob || Boolean(this.getOption('actionState').get('busy'));
      box.title = otherJob ? 'Documents of another job are selected' : '';
    },
    tick(event) {
      this.triggerMethod('document:toggle', this.model, event.currentTarget.checked);
    },
  });

  /** Rows of documents, with a message when there are none. */
  PrintLab.DocumentListView = Marionette.CollectionView.extend({
    className: 'document-list',
    template: _.template('<table class="data-table">' + HEADER + '<tbody></tbody></table>'),
    childViewContainer: 'tbody',
    childView: PrintLab.DocumentRowView,
    emptyView: Marionette.View.extend({
      tagName: 'tr',
      className: 'empty-row',
      template: _.template('<td colspan="<%- columns %>"><%- message %></td>'),
      templateContext() {
        return {
          message: this.getOption('message') || 'No documents.',
          columns: this.getOption('columns') || 7,
        };
      },
    }),
    childViewTriggers: {
      'document:toggle': 'document:toggle',
    },
    templateContext() {
      return { showJob: this.showsJob(), selectable: Boolean(this.getOption('selection')) };
    },
    childViewOptions() {
      return {
        showJob: this.showsJob(),
        selection: this.getOption('selection'),
        actionState: this.getOption('actionState'),
      };
    },
    emptyViewOptions() {
      const columns = (this.showsJob() ? 7 : 6) + (this.getOption('selection') ? 1 : 0);
      return { message: this.getOption('emptyMessage'), columns };
    },
    showsJob() {
      return this.getOption('showJob') !== false;
    },
  });

  /**
   * A job's documents. The tabs are All plus each queue the job's documents are in; a tab sets
   * the collection's view filter, so the rows are filtered in place.
   */
  PrintLab.DocumentsView = PrintLab.DocumentListView.extend({
    className: 'documents',
    showJob: false,
    template: _.template(
      '<div class="queue-tabs" role="group" aria-label="Filter by queue">' +
        '<% _.each(queues, function (q) { %>' +
        '<button type="button" class="queue-tab<% if (q.value === active) { %> is-active<% } %>"' +
        ' data-queue="<%- q.value %>" aria-pressed="<%- q.value === active %>">' +
        '<%- q.label %></button>' +
        '<% }); %>' +
      '</div>' +
      '<table class="data-table">' + HEADER + '<tbody></tbody></table>'
    ),
    events: {
      'click .queue-tab': 'selectQueue',
    },

    initialize() {
      this.queue = '';
    },

    templateContext() {
      const names = _.uniq(this.collection.pluck('queue').filter(Boolean)).sort();
      const queues = [{ value: '', label: 'All (' + this.collection.length + ')' }];
      names.forEach((name) => {
        const count = this.collection.where({ queue: name }).length;
        queues.push({ value: name, label: name + ' (' + count + ')' });
      });
      return {
        queues,
        active: this.queue,
        showJob: this.showsJob(),
        selectable: Boolean(this.getOption('selection')),
      };
    },

    /**
     * What has the focus here, as {selector, attribute, value}: its replacement is the element
     * matching the selector whose attribute has that value. The value is compared, never put
     * into a selector, because it comes from the data (a queue name may hold a quote).
     */
    focusedTarget() {
      const focused = this.el.ownerDocument.activeElement;
      if (!this.el.contains(focused)) return null;
      if (focused.classList.contains('queue-tab')) {
        return { selector: '.queue-tab', attribute: 'data-queue',
          value: focused.getAttribute('data-queue') };
      }
      if (focused.classList.contains('select-document')) {
        return { selector: '.select-document', attribute: 'value',
          value: focused.getAttribute('value') };
      }
      const href = focused.getAttribute('href');
      return href ? { selector: 'a[href]', attribute: 'href', value: href } : null;
    },

    /** The element a focusedTarget() describes, or null. */
    findTarget(target) {
      return [...this.el.querySelectorAll(target.selector)]
        .find((el) => el.getAttribute(target.attribute) === target.value) || null;
    },

    /** Called before the documents are replaced, which removes the rows and any focus in them. */
    rememberFocus() {
      this.focusToRestore = this.focusedTarget();
    },

    /**
     * The documents changed: redraws the tabs and rows. The chosen queue stays chosen (All, if
     * no document is in it any more), and what had the focus keeps it (the first tab, if its
     * document is gone).
     */
    refresh() {
      const focus = this.focusToRestore;
      this.focusToRestore = null;
      if (this.queue && !this.collection.findWhere({ queue: this.queue })) {
        this.queue = '';
        this.removeFilter();
      }
      this.render();
      if (!focus) return;
      const target = this.findTarget(focus) || this.el.querySelector('.queue-tab');
      if (target) target.focus();
    },

    /** Filters the rows to one queue ('' for all). The tabs are re-marked, not re-rendered. */
    selectQueue(event) {
      const queue = event.currentTarget.getAttribute('data-queue') || '';
      this.queue = queue;
      // Marionette passes each child view to the filter, so the queue is read from its model.
      this.setFilter(queue ? (view) => view.model.get('queue') === queue : null);
      this.el.querySelectorAll('.queue-tab').forEach((tab) => {
        const active = tab.getAttribute('data-queue') === queue;
        tab.classList.toggle('is-active', active);
        tab.setAttribute('aria-pressed', String(active));
      });
    },
  });
})(window);
