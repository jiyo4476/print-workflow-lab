/*
 * The operator's actions (PRD-17): the only place the dashboard POSTs. Views only emit intent;
 * the app passes it here. Each action asks for confirmation, and only one request is in flight
 * at a time.
 *
 * `state` is what a view shows: {busy, waiting, message, error, stale}. `busy` is a request in
 * flight; `waiting` is a queued retry whose job hasn't moved yet. Destroying the controller
 * (the app does when the page is left) aborts the request, so a late answer touches nothing.
 */
(function (root) {
  'use strict';

  const { Backbone, Marionette } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  /** A sentence for a refused action, with the API's own message when it sent one. */
  PrintLab.describeActionFailure = function describeActionFailure(what, xhr) {
    const status = xhr && xhr.status;
    if (!status) return 'Could not ' + what + ': the API did not answer.';
    let reason = xhr.responseJSON && xhr.responseJSON.error;
    if (!reason && xhr.responseText) {
      try {
        reason = JSON.parse(xhr.responseText).error;
      } catch (e) {
        reason = null;
      }
    }
    return 'Could not ' + what + (reason ? ': ' + reason : '') + ' (HTTP ' + status + ').';
  };

  PrintLab.ActionsController = Marionette.MnObject.extend({
    /** {@code confirm} (default: the window's) can be swapped by a test. */
    initialize(options) {
      const o = options || {};
      this.confirm = o.confirm || ((message) => root.confirm(message));
      this.state = new Backbone.Model({
        busy: false, waiting: false, message: null, error: null, stale: null,
      });
      this.token = 0;
      this.request = null;
    },

    /** Queues a failed job to run again from the step that failed. Triggers 'retried'. */
    retry(jobId) {
      if (this.state.get('busy') || this.state.get('waiting')) return;
      if (!this.confirm('Retry job ' + jobId + ' from the step that failed?')) return;
      this.post('api/jobs/' + encodeURIComponent(jobId) + '/retry', 'retry the job', (body) => {
        const step = body && body.step;
        this.state.set({
          busy: false,
          waiting: true,
          message: 'Retry queued' + (step ? ' from step ' + step : '') + '.',
        });
        this.trigger('retried');
      });
    },

    post(url, what, done) {
      const token = ++this.token;
      this.state.set({ busy: true, message: null, error: null });
      this.request = Backbone.ajax({
        url,
        type: 'POST',
        dataType: 'json',
        success: (body) => {
          if (token === this.token) done(body);
        },
        error: (xhr) => {
          if (token !== this.token) return;
          this.state.set({ busy: false, error: PrintLab.describeActionFailure(what, xhr) });
        },
      });
    },

    onDestroy() {
      this.token++;
      if (this.request) this.request.abort();
      this.request = null;
    },
  });
})(window);
