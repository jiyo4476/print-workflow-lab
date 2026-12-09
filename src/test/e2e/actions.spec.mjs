/*
 * Retry and Reprint (PRD-15, PRD-17): each asks first, does nothing when cancelled, and changes
 * the jobs when confirmed.
 */
import { test, expect } from './support/fixtures.mjs';
import { allJobs, job, seededJobs } from './support/api.mjs';

/** Counts the page's POSTs to the API, to show a cancelled action sent nothing. */
function countPosts(page) {
  const posts = [];
  page.on('request', (r) => { if (r.method() === 'POST') posts.push(r.url()); });
  return posts;
}

test('cancelling Retry sends nothing', async ({ page, request }) => {
  const failed = (await seededJobs(request))['broken.pdf'];
  await page.goto(`/#jobs/${failed.id}`);
  const posts = countPosts(page);

  page.once('dialog', (dialog) => dialog.dismiss());
  await page.getByRole('button', { name: 'Retry' }).click();

  await expect(page.getByRole('button', { name: 'Retry' })).toBeEnabled();
  expect(posts).toEqual([]);
});

test('a failed job shows its error, and Retry runs it again from the failed step', async ({ page, request }) => {
  const failed = (await seededJobs(request))['broken.pdf'];
  const before = failed.steps.at(-1);
  expect(before).toMatchObject({ name: 'split-and-index', outcome: 'FAILED' });

  await page.goto(`/#jobs/${failed.id}`);
  await expect(page.locator('.job-detail')).toContainText(failed.errorMessage);

  let question;
  page.once('dialog', (dialog) => { question = dialog.message(); dialog.accept(); });
  await page.getByRole('button', { name: 'Retry' }).click();

  await expect(page.locator('.job-actions .action-message'))
    .toHaveText('Retry queued from step split-and-index.');
  expect(question).toBe(`Retry job ${failed.id} from the step that failed?`);

  // The input is still not a PDF: the job runs that step again and fails again.
  await expect.poll(async () => {
    const now = await job(request, failed.id);
    const last = now.steps.at(-1);
    return now.state === 'ERROR' && last.startedAt !== before.startedAt && last.outcome;
  }, { timeout: 30_000 }).toBe('FAILED');
});

test('cancelling Reprint sends nothing', async ({ page, request }) => {
  const source = (await seededJobs(request))['run-ok.pdf'];
  await page.goto(`/#jobs/${source.id}`);
  await page.locator('input.select-document').first().check();
  const posts = countPosts(page);

  page.once('dialog', (dialog) => dialog.dismiss());
  await page.getByRole('button', { name: 'Reprint', exact: true }).click();

  await expect(page.locator('.selection-count')).toHaveText('1 document selected');
  expect(posts).toEqual([]);
  await page.getByRole('button', { name: 'Clear selection' }).click();
  await expect(page.locator('input.select-document:checked')).toHaveCount(0);
});

test('reprinting two documents makes a new job of just those two', async ({ page, request }) => {
  const source = (await seededJobs(request))['run-ok.pdf'];
  const jobsBefore = (await allJobs(request)).length;

  await page.goto(`/#jobs/${source.id}`);
  const boxes = page.locator('input.select-document');
  await boxes.nth(0).check();
  await boxes.nth(1).check();
  await expect(page.locator('.selection-count')).toHaveText('2 documents selected');

  let question;
  page.once('dialog', (dialog) => { question = dialog.message(); dialog.accept(); });
  await page.getByRole('button', { name: 'Reprint', exact: true }).click();

  // The page moves to the new job and says where it came from.
  await expect(page.locator('.job-actions .action-message'))
    .toHaveText(`Reprint of 2 documents from job ${source.id}. This is the new job.`);
  expect(question).toBe(`Reprint 2 documents from job ${source.id}?`);
  const childId = /#jobs\/([^/?]+)$/.exec(page.url())[1];
  expect(childId).not.toBe(source.id);

  await expect.poll(async () => (await job(request, childId)).state, { timeout: 30_000 })
    .toBe('COMPLETE');
  const child = await job(request, childId);
  expect(child.properties.parentJobId).toBe(source.id);
  expect(child.documentCount).toBe(2);
  expect((await allJobs(request)).length).toBe(jobsBefore + 1);
  await expect(page.locator('tr.document-row')).toHaveCount(2);
});
