/*
 * The suite's `test`: Playwright's, with a page that fails the test on an uncaught script error,
 * a console error, or any 5xx response. A failed resource load (a 404 the page asked for and
 * handles) is left to the test.
 */
import { test as base, expect } from '@playwright/test';

export const test = base.extend({
  page: async ({ page }, use) => {
    const problems = [];
    page.on('pageerror', (error) => problems.push(`uncaught: ${error.message}`));
    page.on('console', (message) => {
      if (message.type() === 'error' && !message.text().startsWith('Failed to load resource')) {
        problems.push(`console: ${message.text()}`);
      }
    });
    page.on('response', (response) => {
      if (response.status() >= 500) problems.push(`${response.status()} ${response.url()}`);
    });
    await use(page);
    expect(problems, 'browser errors during the test').toEqual([]);
  },
});

export { expect };
