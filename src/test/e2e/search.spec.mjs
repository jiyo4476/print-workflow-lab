/* Document search and the exceptions queue, across the seeded runs. */
import { test, expect } from './support/fixtures.mjs';
import { documentsOf, seededJobs } from './support/api.mjs';
import { EXCEPTION_COUNT } from './support/env.mjs';

const rows = (page) => page.locator('tr.document-row');

async function search(page, property, value) {
  await page.locator('select[name=property]').selectOption({ label: property });
  await page.locator('input[name=value]').fill(value);
  await page.getByRole('button', { name: 'Search' }).click();
}

test('searching by account number finds that document', async ({ page, request }) => {
  const job = (await seededJobs(request))['run-ok.pdf'];
  const account = (await documentsOf(request, job.id))[3].properties.accountNumber;

  await page.goto('/');
  await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Search' }).click();
  await search(page, 'Account number', account);

  await expect(page).toHaveURL(new RegExp(`#search\\?property=accountNumber&value=${account}$`));
  await expect(rows(page).first()).toBeVisible();
  for (const text of await rows(page).allInnerTexts()) {
    expect(text).toContain(account);
  }
});

test('a search with no match says so, and survives a reload', async ({ page }) => {
  await page.goto('/#search');
  await search(page, 'Name', 'no-such-customer-zzz');

  await expect(page.locator('.search-summary').first()).toHaveText('No documents match.');
  await expect(rows(page)).toHaveCount(0);

  await page.reload();
  await expect(page.locator('input[name=value]')).toHaveValue('no-such-customer-zzz');
  await expect(page.locator('select[name=property]')).toHaveValue('name');
  await expect(page.locator('.search-summary').first()).toHaveText('No documents match.');
});

test('exceptions lists every bad-address document from the PDF and AFP runs', async ({ page, request }) => {
  const jobs = await seededJobs(request);

  await page.goto('/');
  await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Exceptions' }).click();

  await expect(page.locator('.search h2')).toHaveText('Exceptions');
  await expect(page.locator('.search-summary').first())
    .toHaveText(`Showing 1–${EXCEPTION_COUNT} of ${EXCEPTION_COUNT}.`);
  await expect(rows(page)).toHaveCount(EXCEPTION_COUNT);
  await expect(rows(page).filter({ hasText: jobs['run-bad.pdf'].id })).toHaveCount(4);
  await expect(rows(page).filter({ hasText: jobs['run.afp'].id })).toHaveCount(3);
});
