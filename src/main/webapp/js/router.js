/*
 * Hash routes (PRD-16 FR-1). Each handler only calls an app method: the app picks the controller
 * and the View. Backbone decodes the :id parameters itself.
 */
(function (root) {
  'use strict';

  const { Backbone } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  PrintLab.DashboardRouter = Backbone.Router.extend({
    routes: {
      '': 'jobs',
      'jobs(?*query)': 'jobs',
      'jobs/:id': 'job',
      'search(?*query)': 'search',
      'exceptions(?*query)': 'exceptions',
      'documents/:id/structure(?*query)': 'structure',
      '*unknown': 'jobs',
    },

    initialize(options) {
      this.app = options.app;
    },

    jobs(query) {
      this.app.showJobs(query);
    },

    job(id) {
      this.app.showJob(id);
    },

    search(query) {
      this.app.showSearch(query);
    },

    exceptions(query) {
      this.app.showExceptions(query);
    },

    structure(id, query) {
      this.app.showStructure(id, query);
    },
  });
})(window);
