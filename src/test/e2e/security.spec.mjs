/*
 * What the app promises about hostile input and other sites: file-derived text is shown as text,
 * foreign Host headers and cross-site POSTs are refused, and errors never show Tomcat's page.
 */
import { test, expect } from './support/fixtures.mjs';
import { seededJobs } from './support/api.mjs';

test('HTML in a job ticket is shown as text and never runs', async ({ page, request }) => {
  const job = (await seededJobs(request))['xss.pdf'];
  await page.goto(`/#jobs/${job.id}`);

  await expect(page.locator('.region-properties')).toContainText('<img src=x onerror="window.__xss=1">');
  await expect(page.locator('.region-properties img')).toHaveCount(0);
  expect(await page.evaluate(() => window.__xss)).toBeUndefined();
});

test('a Host header that is not allowed gets 421, for the API and static files alike', async ({ request }) => {
  for (const url of ['/api/jobs', '/index.html']) {
    const response = await request.get(url, { headers: { Host: 'evil.example' } });
    expect(response.status(), url).toBe(421);
    expect(await response.text(), url).not.toMatch(/Apache Tomcat/i);
  }
});

test('a cross-site POST is refused', async ({ request }) => {
  const job = (await seededJobs(request))['broken.pdf'];
  const response = await request.post(`/api/jobs/${job.id}/retry`, {
    headers: { Origin: 'https://evil.example', 'Sec-Fetch-Site': 'cross-site' },
  });
  expect(response.status()).toBe(403);
  expect(await response.json()).toEqual({ error: 'requests from another site are refused', status: 403 });
});

test('API errors are JSON without a stack trace', async ({ request }) => {
  const response = await request.get('/api/documents/999999999/file');
  expect(response.status()).toBe(404);
  expect(await response.json()).toEqual({ error: 'there is no document with id 999999999', status: 404 });
});

test('a missing static file never shows Tomcat\'s error page', async ({ request }) => {
  const response = await request.get('/no-such-page.html');
  expect(response.status()).toBe(404);
  const body = await response.text();
  expect(body).not.toMatch(/Apache Tomcat|<html/i);
  expect(response.headers()['x-frame-options']).toBe('DENY');
});

test.describe('on a phone', () => {
  test.use({ viewport: { width: 375, height: 812 } });

  test('the jobs list fits the screen without scrolling sideways', async ({ page }) => {
    await page.goto('/');
    await expect(page.locator('tr.job-row').first()).toBeVisible();
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(overflow).toBeLessThanOrEqual(0);
  });
});
