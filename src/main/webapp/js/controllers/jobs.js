/*
 * The jobs list and one job's detail. Controllers own the data, the requests and the timers;
 * they tell the app what happened by events ('loaded', 'error') and never touch a View.
 *
 * Every load takes a token. Starting a new load aborts the one in flight, and a callback whose
 * token is no longer current is ignored, so an old response never overwrites a newer one.
 */
(function (root) {
  'use strict';

  const { Backbone, Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  /** How often the jobs list refreshes (PRD-16 FR-3). */
  PrintLab.JOBS_POLL_MS = 5000;
  /** How often an unfinished job's page refreshes (PRD-17). */
  PrintLab.JOB_POLL_MS = 3000;

  /**
   * A resumed job is saved as ERROR, with a RETRIED step last, until the resumed step finishes
   * (WorkflowEngine.resume), so that state alone doesn't mean the job has stopped.
   */
  const resuming = (job) => {
    const last = _.last(job.get('steps') || []);
    return job.get('state') === 'ERROR' && Boolean(last) && last.outcome === 'RETRIED';
  };

  /** What changes when a job moves: used to tell that a queued retry has started. */
  const history = (job) => JSON.stringify(job.get('steps') || []);

  /**
   * The jobs list. {@code start()} loads it now, then again {@code pollMs} after each answer
   * (success or failure), so a slow answer is waited for rather than cancelled by the next poll.
   * {@code timers} (default: the window's setTimeout and clearTimeout) can be swapped for a test
   * clock.
   */
  PrintLab.JobsController = Marionette.MnObject.extend({
    initialize(options) {
      const o = options || {};
      this.timers = o.timers || root;
      /** When the list last loaded (null until it has); {@code now} can be a test clock. */
      this.now = o.now || (() => new Date());
      this.lastLoadedAt = null;
      this.pollMs = o.pollMs || PrintLab.JOBS_POLL_MS;
      this.jobs = new PrintLab.JobCollection(null, { state: o.state, limit: o.limit });
      this.token = 0;
      this.request = null;
      this.timer = null;
      this.polling = false;
    },

    start() {
      this.polling = true;
      this.refresh();
    },

    /**
     * Fetches the list now. Aborts a refresh that is still in flight and the timer for the next
     * one; once this one answers, the next is due {@code pollMs} later.
     */
    refresh() {
      const token = ++this.token;
      this.stopTimer();
      if (this.request) this.request.abort();
      // Collection.fetch would apply the response before calling success.
      this.request = Backbone.ajax({
        url: this.jobs.url(),
        dataType: 'json',
        success: (body) => {
          if (token !== this.token) return;
          this.request = null;
          this.jobs.set(body);
          this.lastLoadedAt = this.now();
          this.trigger('loaded', this.jobs);
          this.schedule();
        },
        error: (xhr) => {
          if (token !== this.token) return;
          this.request = null;
          this.trigger('error', xhr);
          this.schedule();
        },
      });
    },

    schedule() {
      this.stopTimer();
      if (this.polling) {
        this.timer = this.timers.setTimeout(() => this.refresh(), this.pollMs);
      }
    },

    stopTimer() {
      if (this.timer !== null) this.timers.clearTimeout(this.timer);
      this.timer = null;
    },

    onDestroy() {
      this.polling = false;
      this.stopTimer();
      this.token++;
      if (this.request) this.request.abort();
      this.request = null;
    },
  });

  /**
   * One job's detail: the job and its documents, loaded together. {@code load()} runs it again,
   * which is what Retry does after a failure.
   *
   * After a load, `watch()` keeps the page current while the job is unfinished: it refreshes the
   * same job, documents and steps in place, so views redraw from their events. `awaitRetry()`
   * does the same for a failed job whose retry is queued, until its step history changes and
   * the resumed step has finished or the job is processing ('retry:started'). Events:
   * 'documents:changing', 'documents:changed', 'refreshed', 'stale'.
   */
  PrintLab.JobDetailController = Marionette.MnObject.extend({
    /** {@code timers} (default: the window's) can be swapped for a test clock. */
    initialize(options) {
      this.jobId = options.id;
      this.timers = options.timers || root;
      this.pollMs = options.pollMs || PrintLab.JOB_POLL_MS;
      this.token = 0;
      this.requests = [];
      this.timer = null;
      this.current = null;
      /** The step history when a retry was queued, until it changes. */
      this.retryFrom = null;
    },

    load() {
      this.current = null;
      this.retryFrom = null;
      this.fetchAll((result) => {
        this.current = result;
        this.trigger('loaded', result);
      }, (xhr) => this.trigger('error', xhr));
    },

    /** Schedules the next refresh, if the job can still change. */
    watch() {
      this.stopTimer();
      if (!this.current) return;
      const job = this.current.job;
      const state = job.get('state');
      const finished = state === 'COMPLETE' || (state === 'ERROR' && !resuming(job));
      if (finished && this.retryFrom === null) return;
      this.timer = this.timers.setTimeout(() => this.refresh(), this.pollMs);
    },

    /** A retry was queued: refresh now, and go on until the job's history moves. */
    awaitRetry() {
      if (!this.current) return;
      this.retryFrom = history(this.current.job);
      this.refresh();
    },

    /** Loads again and applies what changed to the models already on screen. */
    refresh() {
      this.stopTimer();
      this.fetchAll((fresh) => {
        // finally: a view that throws while redrawing must not stop the page refreshing.
        try {
          const { job, documents, steps } = this.current;
          if (!_.isEqual(job.toJSON(), fresh.job.toJSON())) {
            // Cleared first, so a field the API no longer sends (an error message) goes too.
            job.clear({ silent: true });
            job.set(fresh.job.toJSON());
            steps.reset(fresh.steps.toJSON());
          }
          if (this.current.documentsTotal !== fresh.documentsTotal
              || !_.isEqual(documents.toJSON(), fresh.documents.toJSON())) {
            this.current.documentsTotal = fresh.documentsTotal;
            this.trigger('documents:changing');
            documents.reset(fresh.documents.toJSON());
            this.trigger('documents:changed', fresh.documentsTotal, documents);
          }
          if (this.retryFrom !== null && history(job) !== this.retryFrom && !resuming(job)) {
            this.retryFrom = null;
            this.trigger('retry:started');
          }
          this.trigger('refreshed');
        } finally {
          this.watch();
        }
      }, (xhr) => {
        // The page stays as it was; the next refresh tries again.
        this.trigger('stale', xhr);
        this.timer = this.timers.setTimeout(() => this.refresh(), this.pollMs);
      });
    },

    stopTimer() {
      if (this.timer !== null) this.timers.clearTimeout(this.timer);
      this.timer = null;
    },

    /** Fetches the job and its documents together; the latest call wins. */
    fetchAll(done, failure) {
      const token = ++this.token;
      this.abortRequests();

      const job = new PrintLab.Job({ id: this.jobId });
      const documents = new PrintLab.JobDocumentCollection(null, { jobId: this.jobId });
      let waiting = 2;
      let failed = false;
      let documentsTotal = null;
      const settle = () => {
        waiting -= 1;
        if (token === this.token && waiting === 0 && !failed) {
          done({
            job,
            documents,
            documentsTotal,
            steps: new PrintLab.StepCollection(job.get('steps') || []),
          });
        }
      };
      const fail = (xhr) => {
        if (token !== this.token || failed) return;
        failed = true;
        this.abortRequests();
        failure(xhr);
      };
      const jobRequest = job.fetch({
        success: settle,
        error: (model, xhr) => fail(xhr),
      });
      // Backbone.ajax rather than documents.fetch: the total is in the response header, and
      // fetch sets its xhr only after the request starts (see SearchController).
      const documentsRequest = Backbone.ajax({
        url: documents.url(),
        dataType: 'json',
        success: (body, status, xhr) => {
          if (token !== this.token) return;
          documents.reset(body);
          const header = xhr && xhr.getResponseHeader('X-Total-Count');
          documentsTotal = header === null || header === undefined ? null : Number(header);
          settle();
        },
        error: (xhr) => fail(xhr),
      });
      this.requests = [jobRequest, documentsRequest];
    },

    abortRequests() {
      this.requests.forEach((request) => request && request.abort());
      this.requests = [];
    },

    onDestroy() {
      this.token++;
      this.stopTimer();
      this.abortRequests();
    },
  });
})(window);
