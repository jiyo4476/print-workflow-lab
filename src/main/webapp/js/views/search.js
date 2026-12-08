/*
 * Document search: a form (property and value), a status line ("Searching…", "Showing 1–50 of
 * N", or a message), Previous / Next paging above and below the results, and the results table.
 * The view emits 'search:submit' and 'page:change'; the app turns each into a new #search URL,
 * so the search runs from the route. Given `selection` and `actionState`, results can be ticked
 * and reprinted.
 *
 * The Exceptions page is the same list for one queue (criteria {queue, offset}): a heading in
 * place of the form.
 */
(function (root) {
  'use strict';

  const { Backbone, Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  const PROPERTY_LABELS = {
    accountNumber: 'Account number',
    name: 'Name',
    zip: 'Zip',
  };

  /**
   * The page model: {criteria, total, offset, limit, error, loading}. The view re-renders when
   * it changes, so the summary and the buttons always match the last response.
   */
  PrintLab.SearchPage = Backbone.Model.extend({
    defaults: {
      criteria: null,
      total: null,
      offset: 0,
      limit: PrintLab.SEARCH_PAGE_SIZE,
      error: null,
      loading: false,
    },
  });

  const PAGING =
    '<div class="paging">' +
      '<button type="button" class="page-prev"<% if (!hasPrevious) { %> disabled<% } %>>Previous</button>' +
      '<button type="button" class="page-next"<% if (!hasNext) { %> disabled<% } %>>Next</button>' +
    '</div>';

  PrintLab.SearchView = Marionette.View.extend({
    className: 'search',
    template: _.template(
      '<% if (queue) { %><h2>Exceptions</h2><% } else { %>' +
      '<form class="search-form">' +
        '<label>Search by ' +
          '<select name="property">' +
          '<% _.each(properties, function (p) { %>' +
          '<option value="<%- p.value %>"<% if (p.selected) { %> selected<% } %>><%- p.label %></option>' +
          '<% }); %>' +
          '</select>' +
        '</label>' +
        '<label><span class="value-label"><%- valueLabel %></span>' +
          ' <input name="value" type="search" value="<%- value %>"></label>' +
        '<button type="submit">Search</button>' +
      '</form>' +
      '<% } %>' +
      '<% if (error) { %>' +
        '<div class="error-state" role="alert"><p><%- error %></p>' +
        '<button type="button" class="retry">Retry</button></div>' +
      '<% } else if (loading) { %>' +
        '<p class="search-summary" aria-live="polite">Searching…</p>' +
      '<% } else if (summary) { %>' +
        '<p class="search-summary" aria-live="polite"><%- summary %></p>' +
        '<% if (paged) { %>' + PAGING + '<% } %>' +
      '<% } %>' +
      '<div class="region-reprint"></div>' +
      '<div class="region-results"<% if (loading) { %> aria-busy="true"<% } %>></div>' +
      '<% if (!error && !loading && paged) { %>' + PAGING + '<% } %>'
    ),
    regions: {
      reprint: '.region-reprint',
      results: '.region-results',
    },
    childViewTriggers: {
      'document:toggle': 'document:toggle',
      'reprint:documents': 'reprint:documents',
      'selection:clear': 'selection:clear',
    },
    events: {
      'submit .search-form': 'submitSearch',
      'change select[name="property"]': 'propertyChanged',
      'click .page-prev': 'previousPage',
      'click .page-next': 'nextPage',
      'click .retry': 'retrySearch',
    },
    modelEvents: {
      change: 'render',
    },

    initialize(options) {
      this.documents = this.getOption('documents');
    },

    templateContext() {
      const page = this.model.toJSON();
      const criteria = page.criteria || {};
      const selected = criteria.property || PrintLab.SEARCH_PROPERTIES[0];
      const properties = PrintLab.SEARCH_PROPERTIES.map((p) => ({
        value: p,
        label: PROPERTY_LABELS[p] || p,
        selected: p === selected,
      }));
      const hasResults = page.total !== null && !page.error;
      const first = page.total ? page.offset + 1 : 0;
      const last = Math.min(page.offset + page.limit, page.total || 0);
      // A bookmark or the back button can ask for a page the list has since shrunk below.
      const pastEnd = hasResults && page.total > 0 && page.offset >= page.total;
      let summary = '';
      if (pastEnd) {
        summary = 'No documents on this page: there are ' + page.total + ' in all.';
      } else if (hasResults) {
        summary = page.total === 0
          ? (criteria.queue ? 'Nothing to work through.' : 'No documents match.')
          : 'Showing ' + first + '–' + last + ' of ' + page.total + '.';
      }
      return {
        queue: criteria.queue || null,
        properties,
        valueLabel: PROPERTY_LABELS[selected] || selected,
        value: criteria.value || '',
        error: page.error,
        loading: page.loading,
        summary,
        // Paging only shows when there is more than one page, or to lead back from past the end.
        paged: hasResults && (page.total > page.limit || pastEnd),
        hasPrevious: page.offset > 0,
        hasNext: page.offset + page.limit < (page.total || 0),
      };
    },

    onRender() {
      if (!this.model.get('error') && !this.model.get('loading') && this.documents) {
        const criteria = this.model.get('criteria');
        const searched = Boolean(criteria);
        const emptySearch = searched
          ? 'No documents match this search.'
          : 'Search for a document by account, name or zip.';
        const selection = this.getOption('selection');
        const actionState = this.getOption('actionState');
        // Nothing to reprint in an empty list.
        if (selection && searched && this.documents.length) {
          this.showChildView('reprint', new PrintLab.ReprintBarView({
            model: actionState, selection, manyJobs: true,
          }));
        }
        this.showChildView('results', new PrintLab.DocumentListView({
          collection: this.documents,
          selection,
          actionState,
          emptyMessage: criteria && criteria.queue
            ? 'No documents are in ' + criteria.queue + '.'
            : emptySearch,
        }));
      }
    },

    /** The value field's label follows the property: "Account number", "Name" or "Zip". */
    propertyChanged(event) {
      const value = event.currentTarget.value;
      this.el.querySelector('.value-label').textContent = PROPERTY_LABELS[value] || value;
    },

    submitSearch(event) {
      event.preventDefault();
      const form = event.currentTarget;
      this.triggerMethod('search:submit', {
        property: form.elements.property.value,
        value: form.elements.value.value.trim(),
      });
    },

    previousPage() {
      const page = this.model.toJSON();
      if (page.total > 0 && page.offset >= page.total) {
        // Past the end: go to the last page that has rows.
        this.triggerMethod('page:change', Math.floor((page.total - 1) / page.limit) * page.limit);
        return;
      }
      this.triggerMethod('page:change', Math.max(0, page.offset - page.limit));
    },

    nextPage() {
      const page = this.model.toJSON();
      this.triggerMethod('page:change', page.offset + page.limit);
    },

    retrySearch() {
      this.triggerMethod('retry');
    },
  });
})(window);
