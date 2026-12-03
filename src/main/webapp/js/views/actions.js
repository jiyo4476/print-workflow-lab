/*
 * A job's actions: the Retry button of a failed job and what came of pressing it. The view only
 * triggers 'retry:job'; its model is the ActionsController's state, and `job` is the job shown.
 */
(function (root) {
  'use strict';

  const { Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  PrintLab.JobActionsView = Marionette.View.extend({
    className: 'job-actions',
    template: _.template(
      '<% if (failed) { %>' +
        '<button type="button" class="retry-job"<% if (disabled) { %> disabled<% } %>>' +
        '<% if (busy) { %>Retrying…<% } else { %>Retry<% } %></button>' +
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
        disabled: state.get('busy') || state.get('waiting'),
        busy: state.get('busy'),
        message: state.get('message') || '',
        error: state.get('error'),
        stale: state.get('stale'),
      };
    },

    // Rendering replaces the button. If it had focus, focus stays here instead of falling back
    // to the page.
    onBeforeRender() {
      const active = this.el.ownerDocument.activeElement;
      this.hadFocus = active !== this.el && this.el.contains(active);
    },
    onRender() {
      if (!this.hadFocus) return;
      this.hadFocus = false;
      const button = this.el.querySelector('.retry-job:not([disabled])');
      if (button) {
        button.focus();
        return;
      }
      this.el.setAttribute('tabindex', '-1');
      this.el.focus();
    },
  });
})(window);
