/*
 * The jobs list and one job's detail: the rows, the state badges, the step timeline and the
 * properties. Rows trigger 'select' on their link; the list forwards it as 'job:select'.
 */
(function (root) {
  'use strict';

  const { Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  PrintLab.EmptyJobsView = Marionette.View.extend({
    tagName: 'tr',
    className: 'empty-row',
    template: _.template('<td colspan="6"><%- message %></td>'),
    templateContext() {
      return {
        message: this.getOption('message')
          || 'No jobs yet. Drop a file in a hot folder to start one.',
      };
    },
  });

  PrintLab.JobRowView = Marionette.View.extend({
    tagName: 'tr',
    className: 'job-row',
    template: _.template(
      '<td><a class="job-link" href="<%- href %>"><%- id %></a></td>' +
      '<td><span class="badge badge-<%- badge %>"><%- state %></span></td>' +
      '<td><%- phase %></td>' +
      '<td><%- currentStep %></td>' +
      '<td class="num"><%- documentCount %></td>' +
      '<td><% if (started) { %><time datetime="<%- createdAt %>"><%- started %></time><% } %></td>'
    ),
    templateContext() {
      const job = this.model;
      return {
        id: job.id,
        href: '#jobs/' + encodeURIComponent(job.id),
        state: job.get('state') || '',
        badge: PrintLab.badgeClass(job.get('state')),
        phase: String(job.get('phase') || '').toLowerCase(),
        currentStep: job.get('currentStep') || '',
        documentCount: job.get('documentCount') || 0,
        createdAt: job.get('createdAt') || '',
        started: PrintLab.formatStarted(job.get('createdAt')),
      };
    },
    // The link is what a keyboard reaches; a click anywhere on the row does the same, so the
    // target is the whole row, not just the id.
    triggers: {
      'click .job-link': { event: 'select', preventDefault: true, stopPropagation: true },
      click: 'select',
    },
    // A poll updates the models in place, and a CollectionView doesn't redraw a child for
    // that, so each row listens to its own job.
    modelEvents: {
      change: 'render',
    },
    // Redrawing replaces the link; a keyboard user who was on it stays on it.
    onBeforeRender() {
      const link = this.el.querySelector('.job-link');
      this.linkHadFocus = Boolean(link) && this.el.ownerDocument.activeElement === link;
    },
    onRender() {
      this.setSelected(this.isSelected === undefined
        ? this.getOption('selectedId') === this.model.id
        : this.isSelected);
      if (this.linkHadFocus) this.el.querySelector('.job-link').focus();
    },
    setSelected(selected) {
      this.isSelected = selected;
      this.el.classList.toggle('is-selected', selected);
      const link = this.el.querySelector('.job-link');
      if (selected) {
        link.setAttribute('aria-current', 'true');
      } else {
        link.removeAttribute('aria-current');
      }
    },
  });

  /** The jobs table. Its rows keep the selection across refreshes (see setSelected). */
  PrintLab.JobsListView = Marionette.CollectionView.extend({
    className: 'jobs-list',
    template: _.template(
      '<table class="data-table">' +
        '<thead><tr><th>Job</th><th>State</th><th>Phase</th><th>Current step</th>' +
        '<th class="num">Documents</th><th>Started</th></tr></thead>' +
        '<tbody></tbody>' +
      '</table>'
    ),
    childViewContainer: 'tbody',
    childView: PrintLab.JobRowView,
    emptyView: PrintLab.EmptyJobsView,
    emptyViewOptions() {
      return { message: this.getOption('emptyMessage') };
    },
    childViewTriggers: {
      select: 'job:select',
    },
    childViewOptions() {
      return { selectedId: this.selectedId };
    },

    initialize(options) {
      this.selectedId = (options && options.selectedId) || null;
    },

    // Each refresh makes Marionette re-append every row (it sorts on 'update', even when the
    // order is the same), and moving a focused element drops its focus. Put it back, so polling
    // never takes focus away from a keyboard user.
    onBeforeRenderChildren() {
      const active = this.el.ownerDocument.activeElement;
      this.focusedBeforeRender = active !== this.el && this.el.contains(active) ? active : null;
    },
    onRenderChildren() {
      const focused = this.focusedBeforeRender;
      this.focusedBeforeRender = null;
      if (focused && focused.isConnected && this.el.ownerDocument.activeElement !== focused) {
        focused.focus();
      }
    },

    /** Marks one job's row as selected, and keeps it selected when the list refreshes. */
    setSelected(id) {
      this.selectedId = id || null;
      this.children.each((view) => view.setSelected(view.model.id === this.selectedId));
    },
  });

  /**
   * The line above the jobs table: when the list last loaded, or, when a refresh failed, a
   * banner that says the list is stale and offers Retry. Its model is {updatedAt, error}. The
   * table stays on screen either way, so one failed poll never takes the list away.
   */
  PrintLab.JobsStatusView = Marionette.View.extend({
    className: 'jobs-status',
    template: _.template(
      '<% if (error) { %>' +
        '<div class="stale-banner" role="alert">' +
          '<p><%- error %><% if (updated) { %> Showing the list from <%- updated %>.<% } %></p>' +
          '<button type="button" class="retry">Retry</button>' +
        '</div>' +
      '<% } else if (updated) { %>' +
        '<p class="muted jobs-updated">Updated <%- updated %>. Refreshes every <%- seconds %> s.</p>' +
      '<% } %>'
    ),
    triggers: {
      'click .retry': 'retry',
    },
    modelEvents: {
      change: 'render',
    },
    templateContext() {
      const at = this.model.get('updatedAt');
      return {
        error: this.model.get('error'),
        updated: at ? PrintLab.formatClock(at) : '',
        seconds: Math.round(PrintLab.JOBS_POLL_MS / 1000),
      };
    },
    // Rendering replaces the Retry button. If it had focus, focus stays in this line instead of
    // falling back to the page.
    onBeforeRender() {
      const active = this.el.ownerDocument.activeElement;
      this.hadFocus = active !== this.el && this.el.contains(active);
    },
    onRender() {
      if (!this.hadFocus) return;
      this.hadFocus = false;
      this.el.setAttribute('tabindex', '-1');
      this.el.focus();
    },
  });

  /**
   * The jobs page: a heading, All / Failed links ({@code state: 'ERROR'} is the failed view, a
   * #jobs?state=ERROR route, so it can be bookmarked), the status line and the table.
   */
  PrintLab.JobsPageView = Marionette.View.extend({
    className: 'jobs-page',
    template: _.template(
      '<h2>Jobs</h2>' +
      '<nav class="job-filter" aria-label="Show jobs">' +
        '<a href="#jobs"<% if (!failedOnly) { %> class="is-active" aria-current="page"<% } %>>All</a>' +
        '<a href="#jobs?state=ERROR"<% if (failedOnly) { %> class="is-active" aria-current="page"<% } %>>' +
        'Failed</a>' +
      '</nav>' +
      '<div class="region-status"></div>' +
      '<div class="region-list"></div>'
    ),
    templateContext() {
      return { failedOnly: this.getOption('state') === 'ERROR' };
    },
    regions: {
      status: '.region-status',
      list: '.region-list',
    },
    childViewTriggers: {
      'job:select': 'job:select',
      retry: 'retry',
    },
    onRender() {
      this.showChildView('status', new PrintLab.JobsStatusView({
        model: this.getOption('statusModel'),
      }));
      this.showChildView('list', new PrintLab.JobsListView({
        collection: this.collection,
        selectedId: this.getOption('selectedId'),
        emptyMessage: this.getOption('state') === 'ERROR' ? 'No failed jobs.' : null,
      }));
    },
  });

  /** The job's properties as a definition list. */
  PrintLab.JobPropertiesView = Marionette.View.extend({
    className: 'job-properties',
    modelEvents: {
      'change:properties': 'render',
    },
    template: _.template(
      '<% if (entries.length === 0) { %><p class="muted">No properties.</p><% } else { %>' +
      '<dl class="properties"><% _.each(entries, function (e) { %>' +
      '<dt><%- e[0] %></dt><dd><%- e[1] %></dd>' +
      '<% }); %></dl><% } %>'
    ),
    templateContext() {
      return { entries: _.pairs(this.model.get('properties') || {}) };
    },
  });

  const STEP_ICONS = { ok: '✓', error: '✕', neutral: '–', pending: '…' };

  /**
   * One step of the timeline: an icon, the name, how long it took and its phase. A completed
   * step gets only a green tick (its outcome is read out, not shown); any other outcome also
   * gets a badge, so a failed or skipped step stands out.
   */
  PrintLab.StepRowView = Marionette.View.extend({
    tagName: 'li',
    className() {
      return 'step-row step-' + PrintLab.badgeClass(this.model.get('outcome'));
    },
    template: _.template(
      '<span class="step-icon" aria-hidden="true"><%- icon %></span>' +
      '<span class="step-name"><%- name %>' +
        '<% if (badge === "ok") { %><span class="visually-hidden"> <%- outcome %></span>' +
        '<% } else { %> <span class="badge badge-<%- badge %>"><%- outcome %></span><% } %>' +
      '</span>' +
      '<span class="step-duration"><%- duration %></span>' +
      '<span class="step-phase"><%- phase %></span>'
    ),
    templateContext() {
      const badge = PrintLab.badgeClass(this.model.get('outcome'));
      return {
        name: this.model.get('name') || '',
        outcome: this.model.get('outcome') || '',
        badge,
        icon: STEP_ICONS[badge],
        duration: PrintLab.formatDuration(this.model.get('startedAt'),
          this.model.get('finishedAt')),
        phase: String(this.model.get('phase') || '').toLowerCase(),
      };
    },
  });

  const PHASE_LABELS = { done: 'done', current: 'in progress', failed: 'failed', todo: 'not reached' };

  /**
   * The six phases for a job in {@code state} at {@code phase}: each {name, status}. Phases
   * before the job's are done; its own is done (COMPLETE), failed (ERROR) or current.
   */
  PrintLab.phaseSteps = function phaseSteps(state, phase) {
    const at = PrintLab.PHASES.indexOf(String(phase || '').toLowerCase());
    return PrintLab.PHASES.map((name, i) => {
      let status = 'todo';
      if (at >= 0 && i < at) status = 'done';
      if (at >= 0 && i === at) {
        status = state === 'COMPLETE' ? 'done' : state === 'ERROR' ? 'failed' : 'current';
      }
      return { name, status, label: PHASE_LABELS[status] };
    });
  };

  PrintLab.StepsView = Marionette.CollectionView.extend({
    tagName: 'ol',
    className: 'step-timeline',
    childView: PrintLab.StepRowView,
    emptyView: Marionette.View.extend({
      tagName: 'li',
      className: 'muted',
      template: _.template('No steps have run yet.'),
    }),
  });

  /** A job's state badge, phase bar and error message. Redraws as the job changes. */
  PrintLab.JobHeaderView = Marionette.View.extend({
    template: _.template(
      '<h2>Job <%- id %> <span class="badge badge-<%- badge %>"><%- state %></span></h2>' +
      '<ol class="phase-bar" aria-label="Phases">' +
        '<% _.each(phases, function (p) { %>' +
        '<li class="phase phase-<%- p.status %>"' +
        '<% if (p.status === "current" || p.status === "failed") { %> aria-current="step"<% } %>>' +
        '<%- p.name %><span class="visually-hidden"> (<%- p.label %>)</span></li>' +
        '<% }); %>' +
      '</ol>' +
      '<% if (errorMessage) { %><p class="job-error" role="alert"><%- errorMessage %></p><% } %>'
    ),
    modelEvents: {
      change: 'render',
    },
    templateContext() {
      const job = this.model;
      return {
        id: job.id,
        state: job.get('state') || '',
        badge: PrintLab.badgeClass(job.get('state')),
        phases: PrintLab.phaseSteps(job.get('state'), job.get('phase')),
        errorMessage: job.get('errorMessage') || null,
      };
    },
  });

  /**
   * A job's page: header, properties, the step timeline and documents. Given the actions' state
   * and selection, it also has Retry and Reprint, and triggers 'retry:job', 'document:toggle',
   * 'reprint:documents' and 'selection:clear'.
   */
  PrintLab.JobDetailView = Marionette.View.extend({
    className: 'job-detail',
    template: _.template(
      '<nav class="breadcrumb" aria-label="Breadcrumb"><a href="#jobs">Jobs</a>' +
        '<span class="crumb-sep" aria-hidden="true">›</span>' +
        '<span aria-current="page"><%- id %></span></nav>' +
      '<div class="region-header"></div>' +
      '<div class="region-actions"></div>' +
      '<section><h3>Properties</h3><div class="region-properties"></div></section>' +
      '<section><h3>Steps</h3><div class="region-steps"></div></section>' +
      '<section><h3>Documents</h3>' +
        '<p class="muted documents-note"><%- documentsNote %></p>' +
        '<div class="region-reprint"></div>' +
        '<div class="region-documents"></div></section>'
    ),
    regions: {
      header: '.region-header',
      actions: '.region-actions',
      reprint: '.region-reprint',
      properties: '.region-properties',
      steps: '.region-steps',
      documents: '.region-documents',
    },
    childViewTriggers: {
      'retry:job': 'retry:job',
      'document:toggle': 'document:toggle',
      'reprint:documents': 'reprint:documents',
      'selection:clear': 'selection:clear',
    },
    templateContext() {
      return { id: this.model.id, documentsNote: this.documentsNote() };
    },
    /** A note when the job has more documents than the view was given (the API's cap). */
    documentsNote() {
      const shown = this.getOption('documents').length;
      const total = this.documentsTotal === undefined
        ? this.getOption('documentsTotal')
        : this.documentsTotal;
      if (total === null || total === undefined || total <= shown) return '';
      return 'Showing the first ' + shown + ' of ' + total + ' documents.'
        + ' The queue tabs count only these.';
    },
    /** The documents are about to be replaced. */
    rememberDocumentFocus() {
      this.getChildView('documents').rememberFocus();
    },
    /** The documents changed: redraws the queue tabs (keeping the chosen one) and the note. */
    refreshDocuments(total) {
      this.documentsTotal = total;
      this.el.querySelector('.documents-note').textContent = this.documentsNote();
      this.getChildView('documents').refresh();
    },
    onRender() {
      this.showChildView('header', new PrintLab.JobHeaderView({ model: this.model }));
      const actionState = this.getOption('actionState');
      if (actionState) {
        this.showChildView('actions', new PrintLab.JobActionsView({
          model: actionState, job: this.model,
        }));
      }
      this.showChildView('properties', new PrintLab.JobPropertiesView({ model: this.model }));
      this.showChildView('steps', new PrintLab.StepsView({ collection: this.getOption('steps') }));
      const selection = this.getOption('selection');
      if (selection) {
        this.showChildView('reprint', new PrintLab.ReprintBarView({
          model: actionState, selection,
        }));
      }
      this.showChildView('documents', new PrintLab.DocumentsView({
        collection: this.getOption('documents'), selection, actionState,
      }));
    },
  });
})(window);
