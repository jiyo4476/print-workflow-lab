/* The jobs list, a job's page, its documents and their structure, against the seeded runs. */
import { test, expect } from './support/fixtures.mjs';
import { allJobs, documentsOf, seededJobs } from './support/api.mjs';

const rows = (page) => page.locator('tr.document-row');

test('jobs list shows every job with its state and sends the security headers', async ({ page, request }) => {
  const jobs = await allJobs(request);
  const response = await page.goto('/');

  const headers = response.headers();
  expect(headers['x-frame-options']).toBe('DENY');
  expect(headers['content-security-policy']).toContain("frame-ancestors 'none'");
  expect(headers['x-content-type-options']).toBe('nosniff');

  await expect(page.locator('tr.job-row')).toHaveCount(jobs.length);
  for (const j of jobs) {
    await expect(page.locator('tr.job-row', { hasText: j.id })).toContainText(j.state);
  }
  await expect(page.locator('.shell-health')).toContainText('API up');
});

test('Failed shows only the failed jobs', async ({ page, request }) => {
  const failed = (await allJobs(request)).filter((j) => j.state === 'ERROR');
  expect(failed.length).toBeGreaterThan(0);

  await page.goto('/');
  await page.getByRole('link', { name: 'Failed' }).click();

  await expect(page).toHaveURL(/#jobs\?state=ERROR$/);
  await expect(page.locator('tr.job-row')).toHaveCount(failed.length);
  for (const j of failed) {
    await expect(page.locator('tr.job-row', { hasText: j.id })).toContainText('ERROR');
  }
});

test('clicking a job shows its ticket properties, steps and documents', async ({ page, request }) => {
  const job = (await seededJobs(request))['run-ok.pdf'];

  await page.goto('/');
  await page.locator('tr.job-row', { hasText: job.id }).click();

  await expect(page).toHaveURL(new RegExp(`#jobs/${job.id}$`));
  await expect(page.locator('.region-properties')).toContainText('ACME');
  await expect(page.locator('.step-timeline li')).toHaveCount(job.steps.length);
  await expect(rows(page)).toHaveCount(job.documentCount);
});

test('queue tabs filter a job\'s documents and add up to All', async ({ page, request }) => {
  const job = (await seededJobs(request))['run-bad.pdf'];
  await page.goto(`/#jobs/${job.id}`);

  const tabs = page.locator('button.queue-tab');
  await expect(tabs.first()).toHaveText(`All (${job.documentCount})`);
  const labels = await tabs.allTextContents();
  expect(labels.length, 'a tab for each queue besides All').toBeGreaterThan(2);
  expect(labels).toContainEqual(expect.stringMatching(/^exceptions \(4\)$/));

  let total = 0;
  for (let i = 1; i < labels.length; i++) {
    const count = Number(/\((\d+)\)$/.exec(labels[i])[1]);
    await tabs.nth(i).click();
    await expect(tabs.nth(i)).toHaveAttribute('aria-pressed', 'true');
    await expect(rows(page)).toHaveCount(count);
    total += count;
  }
  expect(total).toBe(job.documentCount);

  await tabs.first().click();
  await expect(rows(page)).toHaveCount(job.documentCount);
});

test('a document link serves its file', async ({ page, request }) => {
  const jobs = await seededJobs(request);
  for (const [file, magic, type] of [['run-ok.pdf', '%PDF-', 'application/pdf'], ['run.afp', 'Z', null]]) {
    await page.goto(`/#jobs/${jobs[file].id}`);
    const href = await rows(page).first().locator('a[target=_blank]').getAttribute('href');

    const response = await request.get(new URL(href, page.url()).toString());
    expect(response.ok(), `${file}: ${response.status()}`).toBe(true);
    if (type) expect(response.headers()['content-type']).toContain(type);
    const body = await response.body();
    // An AFP file starts with the structured field introducer, 0x5A ('Z').
    expect(body.subarray(0, magic.length).toString('latin1'), file).toBe(magic);
  }
});

test('a PDF document\'s structure expands and collapses', async ({ page, request }) => {
  const job = (await seededJobs(request))['run-ok.pdf'];
  await page.goto(`/#jobs/${job.id}`);
  await rows(page).first().getByRole('link', { name: /Structure/ }).click();

  await expect(page).toHaveURL(/#documents\/[^/]+\/structure/);
  await expect(page.locator('.structure-page h2')).toContainText('Structure of document');
  await expect(page.locator('.format-tag')).toHaveText(/pdf/i);

  const visible = page.locator('.region-tree li.node:visible');
  await expect(visible.first()).toBeVisible();
  const expandAll = page.getByRole('button', { name: 'Expand all' });
  if (await expandAll.isEnabled()) await expandAll.click();
  const expanded = await visible.count();

  await page.getByRole('button', { name: 'Collapse all' }).click();
  await expect.poll(() => visible.count()).toBeLessThan(expanded);
});

test('an AFP job lists its documents and shows their structured fields', async ({ page, request }) => {
  const job = (await seededJobs(request))['run.afp'];
  await page.goto(`/#jobs/${job.id}`);
  await expect(rows(page)).toHaveCount(job.documentCount);

  await rows(page).first().getByRole('link', { name: /Structure/ }).click();
  await expect(page.locator('.format-tag')).toHaveText(/afp/i);
  await expect(page.locator('.region-tree')).toContainText(/BNG|Begin Named Group/);
});

test('legacy AFP index names are mapped to the dashboard\'s columns', async ({ page, request }) => {
  const job = (await seededJobs(request))['legacy.afp'];
  const [first] = await documentsOf(request, job.id);
  expect(first.properties.accountNumber, 'MapProperties renamed ACCT_NO').toBeTruthy();

  await page.goto(`/#jobs/${job.id}`);
  await expect(rows(page)).toHaveCount(job.documentCount);
  await expect(rows(page).first()).toContainText(first.properties.accountNumber);
});

test('an unknown job shows an error with Retry, not a blank page', async ({ page }) => {
  await page.goto('/#jobs/doesnotexist');
  await expect(page.locator('.shell-main')).toContainText('Could not load job doesnotexist (HTTP 404)');
  await expect(page.locator('.shell-main').getByRole('button', { name: 'Retry' })).toBeVisible();
});

test('an unknown route falls back to the jobs list', async ({ page }) => {
  await page.goto('/#nowhere/at/all');
  await expect(page.locator('tr.job-row').first()).toBeVisible();
  await expect(page.locator('.jobs-page h2')).toHaveText('Jobs');
});
