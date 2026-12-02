/*
 * Views and helpers used by more than one feature. Views only render and emit intent (a trigger
 * such as 'retry'); the app decides what that means. Every value goes through <%- %>.
 */
(function (root) {
  'use strict';

  const { Marionette, _ } = root;
  const PrintLab = (root.PrintLab = root.PrintLab || {});

  /**
   * The CSS badge for a job state or step outcome: red for a failure, green for done, grey for
   * a step that didn't run or was run again (SKIPPED, RETRIED: normal, not a warning), amber
   * for anything still under way.
   */
  PrintLab.badgeClass = function badgeClass(value) {
    if (value === 'ERROR' || value === 'FAILED') return 'error';
    if (value === 'COMPLETE' || value === 'COMPLETED') return 'ok';
    if (value === 'SKIPPED' || value === 'RETRIED') return 'neutral';
    return 'pending';
  };

  /** The six workflow phases, in order (the Java Phase enum). */
  PrintLab.PHASES = ['receive', 'prepare', 'assemble', 'print', 'insert', 'complete'];

  /**
   * How long a step took, from its ISO start and finish times: '350 ms', '4.2 s' or '3 min 5 s'.
   * Empty when either time is missing or unreadable.
   */
  PrintLab.formatDuration = function formatDuration(startedAt, finishedAt) {
    const ms = Date.parse(finishedAt) - Date.parse(startedAt);
    if (!Number.isFinite(ms) || ms < 0) return '';
    if (ms < 1000) return ms + ' ms';
    if (ms < 60000) return (ms / 1000).toFixed(1) + ' s';
    const seconds = Math.round(ms / 1000);
    return Math.floor(seconds / 60) + ' min ' + (seconds % 60) + ' s';
  };

  /**
   * When something started, for a table cell: HH:MM:SS if it was today, else YYYY-MM-DD HH:MM
   * (browser time zone). Empty for a missing or unreadable time. {@code now} defaults to now.
   */
  PrintLab.formatStarted = function formatStarted(iso, now) {
    const at = new Date(iso);
    if (!iso || Number.isNaN(at.getTime())) return '';
    const today = now || new Date();
    const pad = (n) => String(n).padStart(2, '0');
    const day = at.getFullYear() + '-' + pad(at.getMonth() + 1) + '-' + pad(at.getDate());
    const todayDay = today.getFullYear() + '-' + pad(today.getMonth() + 1) + '-'
      + pad(today.getDate());
    if (day === todayDay) return PrintLab.formatClock(at);
    return day + ' ' + pad(at.getHours()) + ':' + pad(at.getMinutes());
  };

  /** A time of day as HH:MM:SS, in the browser's time zone. */
  PrintLab.formatClock = function formatClock(date) {
    const pad = (n) => String(n).padStart(2, '0');
    return pad(date.getHours()) + ':' + pad(date.getMinutes()) + ':' + pad(date.getSeconds());
  };

  /** A sentence for a failed request, from its status (0 means the API didn't answer). */
  PrintLab.describeFailure = function describeFailure(what, xhr) {
    const status = xhr && xhr.status;
    if (!status) return 'Could not load ' + what + ': the API did not answer.';
    return 'Could not load ' + what + ' (HTTP ' + status + ').';
  };

  /** A message with a Retry button. Pressing Retry triggers 'retry'. */
  PrintLab.ErrorView = Marionette.View.extend({
    className: 'error-state',
    attributes: { role: 'alert' },
    template: _.template(
      '<p><%- message %></p>' +
      '<button type="button" class="retry">Retry</button>'
    ),
    templateContext() {
      return { message: this.getOption('message') || 'Something went wrong.' };
    },
    triggers: {
      'click .retry': 'retry',
    },
  });

  /** A status line for a view that is waiting on the API. */
  PrintLab.PlaceholderView = Marionette.View.extend({
    className: 'placeholder',
    template: _.template('<p><%- message %></p>'),
    templateContext() {
      return { message: this.getOption('message') };
    },
  });
})(window);
