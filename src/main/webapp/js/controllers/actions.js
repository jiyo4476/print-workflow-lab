/*
 * The operator's actions (PRD-17): the only place the dashboard POSTs. Views only emit intent;
 * the app passes it here. Each action asks for confirmation, and only one request is in flight
 * at a time.
 *
 * `state` is what a view shows: {busy, waiting, message, error, errorFrom, stale}. `busy` is the
 * action in flight ('retry', 'reprint' or false); `waiting` is a queued retry whose job hasn't
 * moved yet. Destroying the controller (the app does when the page is left) aborts the request, so
 * a late answer touches nothing.
 *
 * `selection` is the documents ticked for a reprint: {ids, jobId}. They are all of one job,
 * since a reprint takes one job's documents (Q-06).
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

  /** 32 hex digits. (crypto.randomUUID needs HTTPS or localhost; getRandomValues doesn't.) */
  const newKey = () => Array.from(root.crypto.getRandomValues(new Uint8Array(16)),
    (byte) => byte.toString(16).padStart(2, '0')).join('');

  const NOTHING_SELECTED = { ids: [], jobId: null };

  PrintLab.ActionsController = Marionette.MnObject.extend({
    /**
     * {@code confirm} (default: the window's) can be swapped by a test. {@code keys} maps a
     * reprint's document ids to its idempotency key; the app passes one map to every controller,
     * so a reprint that got no answer repeats with the same key after leaving and coming back.
     */
    initialize(options) {
      const o = options || {};
      this.confirm = o.confirm || ((message) => root.confirm(message));
      this.keys = o.keys || new Map();
      this.state = new Backbone.Model({
        busy: false, waiting: false, message: null, error: null, errorFrom: null, stale: null,
      });
      this.selection = new Backbone.Model(NOTHING_SELECTED);
      this.token = 0;
      this.request = null;
    },

    /** Queues a failed job to run again from the step that failed. Triggers 'retried'. */
    retry(jobId) {
      if (this.state.get('busy') || this.state.get('waiting')) return;
      if (!this.confirm('Retry job ' + jobId + ' from the step that failed?')) return;
      const url = 'api/jobs/' + encodeURIComponent(jobId) + '/retry';
      this.post('retry', 'retry the job', { url }, (body) => {
        const step = body && body.step;
        this.state.set({
          busy: false,
          waiting: true,
          message: 'Retry queued' + (step ? ' from step ' + step : '') + '.',
        });
        this.trigger('retried');
      });
    },

    /** Ticks or unticks a document. Another job's document can't join the selection. */
    toggle(document, ticked) {
      if (this.state.get('busy')) return;
      const { ids, jobId } = this.selection.toJSON();
      if (ticked && jobId && document.get('jobId') !== jobId) return;
      const next = ids.filter((id) => id !== document.id);
      if (ticked) next.push(document.id);
      this.selection.set(next.length
        ? { ids: next, jobId: jobId || document.get('jobId') }
        : NOTHING_SELECTED);
    },

    clearSelection() {
      if (!this.state.get('busy')) this.selection.set(NOTHING_SELECTED);
    },

    /** Unticks documents that are no longer listed. */
    keepOnly(listedIds) {
      const { ids, jobId } = this.selection.toJSON();
      const next = ids.filter((id) => listedIds.includes(id));
      if (next.length === ids.length) return;
      this.selection.set(next.length ? { ids: next, jobId } : NOTHING_SELECTED);
    },

    /** Makes a child job of these documents. Triggers 'reprinted' with the API's answer. */
    reprint(selected) {
      if (this.state.get('busy') || !selected.length) return;
      const ids = selected.slice().sort((a, b) => a - b);
      const jobId = this.selection.get('jobId');
      const count = ids.length === 1 ? '1 document' : ids.length + ' documents';
      if (!this.confirm('Reprint ' + count + ' from job ' + jobId + '?')) return;

      const signature = ids.join(',');
      if (!this.keys.has(signature)) this.keys.set(signature, newKey());
      const request = {
        url: 'api/documents/reprint',
        contentType: 'application/json',
        data: JSON.stringify({ documentIds: ids }),
        headers: { 'Idempotency-Key': this.keys.get(signature) },
      };
      this.post('reprint', 'reprint', request, (body) => {
        this.keys.delete(signature);
        this.state.set({ busy: false });
        this.trigger('reprinted', body);
      });
    },

    post(action, what, request, done) {
      const token = ++this.token;
      this.state.set({ busy: action, message: null, error: null, errorFrom: null });
      this.request = Backbone.ajax({
        ...request,
        type: 'POST',
        dataType: 'json',
        success: (body) => {
          if (token === this.token) done(body);
        },
        error: (xhr) => {
          if (token !== this.token) return;
          this.state.set({
            busy: false,
            error: PrintLab.describeActionFailure(what, xhr),
            errorFrom: action,
          });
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
