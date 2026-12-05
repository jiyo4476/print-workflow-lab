/*
 * The dashboard Application and its page shell. The shell owns the layout (header, navigation,
 * main region); the Application owns startup and decides what the main region shows for each
 * route. Starting a feature ends the previous one first, so its controller stops its timers and
 * requests before the next one runs.
 */
(function (root) {
  'use strict';

  const { Backbone, Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  PrintLab.APP_TITLE = 'Print Workflow Lab';

  PrintLab.ShellView = Marionette.View.extend({
    className: 'shell',
    template: _.template(
      '<header class="shell-header">' +
        '<h1><%- title %></h1>' +
        '<nav class="shell-nav" aria-label="Main">' +
          '<a href="#jobs" data-section="jobs">Jobs</a> ' +
          '<a href="#search" data-section="search">Search</a> ' +
          '<a href="#exceptions" data-section="exceptions">Exceptions</a>' +
        '</nav>' +
        '<div class="shell-health"></div>' +
      '</header>' +
      '<main class="shell-main"></main>'
    ),
    templateContext: { title: PrintLab.APP_TITLE },
    regions: {
      health: '.shell-health',
      main: '.shell-main',
    },

    /**
     * Marks the nav link for {@code section} ('jobs', 'search', 'exceptions' or null) as
     * active. It is the current page only when {@code isPage}; a job's detail is inside Jobs but is not the list.
     */
    setSection(section, isPage) {
      this.el.querySelectorAll('.shell-nav a').forEach((link) => {
        const active = link.getAttribute('data-section') === section;
        link.classList.toggle('is-active', active);
        if (active && isPage) {
          link.setAttribute('aria-current', 'page');
        } else {
          link.removeAttribute('aria-current');
        }
      });
    },
  });

  PrintLab.DashboardApp = Marionette.Application.extend({
    region: '#app',
    channelName: 'dashboard',

    onStart() {
      /** Reprints that got no answer, so a repeat sends the same idempotency key. */
      this.reprintKeys = new Map();
      /** What to say on the next job page, after a reprint opened it. */
      this.notice = null;
      this.shell = new PrintLab.ShellView();
      this.showView(this.shell);

      this.health = new PrintLab.HealthModel();
      this.shell.showChildView('health', new PrintLab.HealthView({ model: this.health }));
      this.health.check();
      this.healthTimer = root.setInterval(() => this.health.check(), PrintLab.HEALTH_POLL_MS);

      this.router = new PrintLab.DashboardRouter({ app: this });
      Backbone.history.start();
    },

    /** The browser tab's title and the active nav link for the page a route shows. */
    setPage(title, section, isPage) {
      root.document.title = title ? title + ' · ' + PrintLab.APP_TITLE : PrintLab.APP_TITLE;
      this.shell.setSection(section, Boolean(isPage));
    },

    /**
     * Shows {@code view} in the main region. A route moves focus to the new page
     * ({@code focus: true}), so keyboard users start at its content. Anything else (a load
     * finishing, a refresh) leaves focus alone, unless the element that had it was just
     * replaced: then focus goes to the page instead of being lost.
     */
    showMain(view, options) {
      const main = this.shell.el.querySelector('.shell-main');
      const active = root.document.activeElement;
      const focusIsInside = active !== main && main.contains(active);
      this.shell.showChildView('main', view);
      if ((options && options.focus) || focusIsInside) {
        main.setAttribute('tabindex', '-1');
        main.focus();
      }
      return view;
    },

    mainView() {
      return this.shell.getChildView('main');
    },

    /** A status line while a route's data loads. Routes start here, so it takes focus. */
    loading(message) {
      return this.showMain(new PrintLab.PlaceholderView({ message }), { focus: true });
    },

    /** A failure with a Retry button; {@code onRetry} runs when it is pressed. */
    showError(message, onRetry) {
      const view = new PrintLab.ErrorView({ message });
      this.listenTo(view, 'retry', onRetry);
      return this.showMain(view);
    },

    /** Ends the feature on screen: its controller stops, and the listeners it had go with it. */
    endFeature() {
      this.stopListening();
      if (this.controller) this.controller.destroy();
      this.controller = null;
      if (this.actions) this.actions.destroy();
      this.actions = null;
    },

    /** The actions of the page being shown. */
    createActions() {
      const actions = (this.actions = new PrintLab.ActionsController({
        confirm: this.getOption('confirm'), keys: this.reprintKeys,
      }));
      this.listenTo(actions, 'reprinted', (child) => {
        const count = child.documents === 1 ? '1 document' : child.documents + ' documents';
        this.notice = {
          jobId: child.jobId,
          message: 'Reprint of ' + count + ' from job ' + child.parentJobId
            + '. This is the new job.',
        };
        this.router.navigate('jobs/' + encodeURIComponent(child.jobId), { trigger: true });
      });
      return actions;
    },

    /** Passes a page's selection and reprint intents to the actions. */
    bindSelection(page, actions) {
      this.listenTo(page, 'document:toggle', (document, ticked) => {
        actions.toggle(document, ticked);
      });
      this.listenTo(page, 'selection:clear', () => actions.clearSelection());
      this.listenTo(page, 'reprint:documents', (ids) => actions.reprint(ids));
    },

    /**
     * The jobs list, refreshed every few seconds. Once it is on screen it stays there: a failed
     * refresh only turns the status line into a "stale" banner with Retry, and the next good
     * refresh clears it. Only a first load that fails shows the error page.
     * {@code query} may hold {@code state=ERROR}, which lists only the failed jobs.
     */
    showJobs(query) {
      this.endFeature();
      const state = new URLSearchParams(query || '').get('state') === 'ERROR' ? 'ERROR' : null;
      // The nav's Jobs link (#jobs) is the current page only when the list isn't filtered.
      this.setPage(state ? 'Failed jobs' : 'Jobs', 'jobs', !state);
      const controller = (this.controller = new PrintLab.JobsController({
        state, timers: this.getOption('timers'),
      }));
      const status = new Backbone.Model({ updatedAt: null, error: null });
      const listShown = () => this.mainView() instanceof PrintLab.JobsPageView;

      const showList = () => {
        const page = new PrintLab.JobsPageView({
          collection: controller.jobs,
          statusModel: status,
          selectedId: this.selectedJobId,
          state,
        });
        this.listenTo(page, 'job:select', (row) => {
          this.selectedJobId = row.model.id;
          this.router.navigate('jobs/' + encodeURIComponent(row.model.id), { trigger: true });
        });
        this.listenTo(page, 'retry', () => {
          status.set({ error: null });
          controller.refresh();
        });
        this.showMain(page);
      };

      this.listenTo(controller, 'loaded', () => {
        status.set({ updatedAt: controller.lastLoadedAt, error: null });
        if (!listShown()) showList();
      });
      this.listenTo(controller, 'error', (xhr) => {
        const message = PrintLab.describeFailure('jobs', xhr);
        if (listShown()) {
          status.set({ error: message });
        } else if (!(this.mainView() instanceof PrintLab.ErrorView)) {
          // Polling goes on behind the error page; it isn't redrawn on each failed poll.
          this.showError(message, () => {
            this.loading('Loading jobs…');
            controller.refresh();
          });
        }
      });

      this.loading('Loading jobs…');
      controller.start();
    },

    showJob(id) {
      this.endFeature();
      this.setPage('Job ' + id, 'jobs', false);
      this.selectedJobId = id;
      const controller = (this.controller = new PrintLab.JobDetailController({
        id, timers: this.getOption('timers'),
      }));
      const actions = this.createActions();
      if (this.notice && this.notice.jobId === id) {
        actions.state.set({ message: this.notice.message });
      }
      this.notice = null;
      let page = null;

      this.listenTo(controller, 'loaded', ({ job, documents, documentsTotal, steps }) => {
        page = new PrintLab.JobDetailView({
          model: job, documents, documentsTotal, steps,
          actionState: actions.state, selection: actions.selection,
        });
        this.listenTo(page, 'retry:job', () => actions.retry(id));
        this.bindSelection(page, actions);
        this.showMain(page);
        controller.watch();
      });
      this.listenTo(actions, 'retried', () => controller.awaitRetry());
      this.listenTo(controller, 'retry:started', () => {
        actions.state.set({ waiting: false, message: null });
      });
      this.listenTo(controller, 'documents:changing', () => page.rememberDocumentFocus());
      this.listenTo(controller, 'documents:changed', (total, documents) => {
        actions.keepOnly(documents.map((document) => document.id));
        page.refreshDocuments(total);
      });
      this.listenTo(controller, 'refreshed', () => actions.state.set({ stale: null }));
      this.listenTo(controller, 'stale', (xhr) => {
        actions.state.set({
          stale: PrintLab.describeFailure('the latest state', xhr) + ' Trying again.',
        });
      });
      this.listenTo(controller, 'error', (xhr) => {
        this.showError(PrintLab.describeFailure('job ' + id, xhr), () => {
          this.loading('Loading job…');
          controller.load();
        });
      });

      this.loading('Loading job…');
      controller.load();
    },

    /** {@code query} is the part of the URL after '?': property, value and offset. */
    showSearch(query) {
      this.endFeature();
      const params = new URLSearchParams(query || '');
      const property = PrintLab.SEARCH_PROPERTIES.includes(params.get('property'))
        ? params.get('property')
        : PrintLab.SEARCH_PROPERTIES[0];
      const value = params.get('value') || '';
      const offset = this.offsetFrom(params);
      this.setPage(value ? 'Search: ' + value : 'Search', 'search', true);
      this.showDocumentList(value ? { property, value, offset } : null, 'search results');
    },

    /** Documents in the exception queue of every job. {@code query} may hold the offset. */
    showExceptions(query) {
      this.endFeature();
      const offset = this.offsetFrom(new URLSearchParams(query || ''));
      this.setPage('Exceptions', 'exceptions', true);
      this.showDocumentList({ queue: PrintLab.EXCEPTIONS_QUEUE, offset }, 'exceptions');
    },

    offsetFrom(params) {
      return Math.max(0, parseInt(params.get('offset') || '0', 10) || 0);
    },

    /** One page of documents from across jobs: a search's results, or a queue. */
    showDocumentList(criteria, what) {
      const controller = (this.controller = new PrintLab.SearchController());
      const page = new PrintLab.SearchPage({
        criteria, limit: PrintLab.SEARCH_PAGE_SIZE, loading: Boolean(criteria),
      });
      const actions = this.createActions();
      const view = new PrintLab.SearchView({
        model: page, documents: controller.documents,
        actionState: actions.state, selection: actions.selection,
      });
      this.bindSelection(view, actions);

      this.listenTo(view, 'search:submit', (submitted) => {
        if (submitted.value) {
          this.navigateSearch(submitted.property, submitted.value, 0);
        }
      });
      this.listenTo(view, 'page:change', (newOffset) => {
        if (criteria.queue) {
          this.router.navigate('exceptions' + (newOffset ? '?offset=' + newOffset : ''),
            { trigger: true });
        } else {
          this.navigateSearch(criteria.property, criteria.value, newOffset);
        }
      });
      this.listenTo(view, 'retry', () => {
        page.set({ error: null, loading: true });
        controller.search(page.get('criteria'));
      });
      this.listenTo(controller, 'loaded', ({ criteria: done, total, offset: at }) => {
        page.set({ criteria: done, total, offset: at, error: null, loading: false });
      });
      this.listenTo(controller, 'error', (xhr, failed) => {
        page.set({
          criteria: failed,
          error: PrintLab.describeFailure(what, xhr),
          loading: false,
        });
      });

      this.showMain(view, { focus: true });
      if (criteria) controller.search(criteria);
    },

    navigateSearch(property, value, offset) {
      const params = new URLSearchParams();
      params.set('property', property);
      params.set('value', value);
      if (offset) params.set('offset', String(offset));
      this.router.navigate('search?' + params.toString(), { trigger: true });
    },

    /** {@code query} may name the document's job ({@code job=…}), for the breadcrumb. */
    showStructure(id, query) {
      this.endFeature();
      this.setPage('Document ' + id + ' structure', null, false);
      const jobId = new URLSearchParams(query || '').get('job');
      const controller = (this.controller = new PrintLab.StructureController({ documentId: id }));

      this.listenTo(controller, 'loaded', ({ roots, truncated, format }) => {
        this.showMain(new PrintLab.StructurePageView({
          documentId: id, jobId, format, roots, truncated,
        }));
      });
      this.listenTo(controller, 'error', (xhr) => {
        this.showError(PrintLab.describeFailure('the structure', xhr), () => {
          this.loading('Loading structure…');
          controller.load();
        });
      });

      this.loading('Loading structure…');
      controller.load();
    },
  });
})(window);
