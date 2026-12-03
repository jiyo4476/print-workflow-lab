/*
 * The actions' buttons and what came of pressing them. JobActionsView has a failed job's Retry;
 * ReprintBarView reprints the ticked documents. The views only trigger 'retry:job',
 * 'reprint:documents' and 'selection:clear'; their model is the ActionsController's state.
 */
(function (root) {
  'use strict';

  const { Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  // Rendering replaces the buttons. If one had the focus, it goes to its replacement, or stays
  // on the view when that is gone or disabled, instead of falling back to the page.
  const KEEPS_FOCUS = {
    onBeforeRender() {
      const active = this.el.ownerDocument.activeElement;
      this.focused = active !== this.el && this.el.contains(active) ? active.className : null;
    },
    onRender() {
      if (this.focused === null || this.focused === undefined) return;
      const button = Array.from(this.el.querySelectorAll('button:not([disabled])'))
        .find((candidate) => candidate.className === this.focused);
      this.focused = null;
      if (button) {
        button.focus();
        return;
      }
      this.el.setAttribute('tabindex', '-1');
      this.el.focus();
    },
  };

  PrintLab.JobActionsView = Marionette.View.extend({
    ...KEEPS_FOCUS,
    className: 'job-actions',
    template: _.template(
      '<% if (failed) { %>' +
        '<button type="button" class="retry-job"<% if (disabled) { %> disabled<% } %>>' +
        '<% if (retrying) { %>Retrying…<% } else { %>Retry<% } %></button>' +
      '<% } %>' +
      '<p class="action-message" role="status"><%- message %></p>' +
      '<% if (error) { %><p class="action-error" role="alert"><%- error %></p><% } %>' +
      '<% if (stale) { %><p class="muted action-stale"><%- stale %></p><% } %>'
    ),
    triggers: {
      'click .retry-job': 'retry:job',
    },
    modelEvents: {
      change: 'render',
    },

    initialize(options) {
      this.job = options.job;
      this.listenTo(this.job, 'change', this.render);
    },

    templateContext() {
      const state = this.model;
      return {
        failed: this.job.get('state') === 'ERROR',
        disabled: Boolean(state.get('busy') || state.get('waiting')),
        retrying: state.get('busy') === 'retry',
        message: state.get('message') || '',
        // A reprint's error is shown by its own button.
        error: state.get('errorFrom') === 'reprint' ? null : state.get('error'),
        stale: state.get('stale'),
      };
    },
  });

  /** The Reprint button for the ticked documents. `selection` is the controller's. */
  PrintLab.ReprintBarView = Marionette.View.extend({
    ...KEEPS_FOCUS,
    className: 'reprint-bar',
    template: _.template(
      '<button type="button" class="reprint"<% if (!canReprint) { %> disabled<% } %>>' +
        '<% if (reprinting) { %>Reprinting…<% } else { %>Reprint<% } %></button>' +
      '<% if (count) { %>' +
        ' <button type="button" class="clear-selection"<% if (reprinting) { %> disabled<% } %>>' +
        'Clear selection</button>' +
      '<% } %>' +
      ' <span class="selection-count" role="status"><%- summary %></span>' +
      '<% if (note) { %><p class="muted selection-note"><%- note %></p><% } %>' +
      '<% if (error) { %><p class="action-error" role="alert"><%- error %></p><% } %>'
    ),
    triggers: {
      'click .clear-selection': 'selection:clear',
    },
    events: {
      'click .reprint': 'reprint',
    },
    modelEvents: {
      change: 'render',
    },

    initialize(options) {
      this.selection = options.selection;
      this.listenTo(this.selection, 'change', this.render);
    },

    templateContext() {
      const state = this.model;
      const { ids, jobId } = this.selection.toJSON();
      const busy = Boolean(state.get('busy'));
      return {
        count: ids.length,
        canReprint: ids.length > 0 && !busy,
        reprinting: state.get('busy') === 'reprint',
        summary: ids.length
          ? ids.length + (ids.length === 1 ? ' document ' : ' documents ') + 'selected'
          : 'Tick documents to reprint them.',
        // Only a list that spans jobs has rows that the selection rules out.
        note: ids.length && this.getOption('manyJobs')
          ? 'A reprint takes one job. These are from job ' + jobId
            + ', so other jobs\' documents can\'t be ticked.'
          : null,
        error: state.get('errorFrom') === 'reprint' ? state.get('error') : null,
      };
    },

    reprint() {
      this.triggerMethod('reprint:documents', this.selection.get('ids').slice());
    },
  });
})(window);
