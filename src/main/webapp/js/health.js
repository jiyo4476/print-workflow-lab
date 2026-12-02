/*
 * API health: a Backbone Model for GET api/health and a Marionette View showing it as a dot and
 * a few words ("API up"). It is drawn differently from the job state badges, so it isn't read as
 * a job's state. The app checks it again every HEALTH_POLL_MS, so it doesn't go stale.
 * Templates use <%- %> (escaped) for every value — data is rendered as text, never as HTML.
 */
(function (root) {
  'use strict';

  const { Backbone, Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  /** How often the app checks the API's health again. */
  PrintLab.HEALTH_POLL_MS = 30000;

  const LOOKS = {
    CHECKING: { tone: 'pending', text: 'Checking API' },
    UP: { tone: 'ok', text: 'API up' },
    UNREACHABLE: { tone: 'error', text: 'API unreachable' },
  };

  PrintLab.HealthModel = Backbone.Model.extend({
    // Relative, so it works whatever context path Tomcat deploys the WAR under.
    url: 'api/health',
    defaults: { status: 'CHECKING' },

    /** Fetches status; any failure (network, 5xx, bad JSON) shows as UNREACHABLE. */
    check() {
      return this.fetch({
        error: () => this.set({ status: 'UNREACHABLE' }),
      });
    },
  });

  PrintLab.HealthView = Marionette.View.extend({
    tagName: 'span',
    className: 'health',
    template: _.template(
      '<span class="health-status health-<%- tone %>">' +
        '<span class="health-dot" aria-hidden="true"></span><%- text %></span>'
    ),
    templateContext() {
      const status = this.model.get('status');
      return LOOKS[status] || { tone: 'error', text: 'API: ' + status };
    },
    modelEvents: {
      'change:status': 'render',
    },
  });
})(window);
