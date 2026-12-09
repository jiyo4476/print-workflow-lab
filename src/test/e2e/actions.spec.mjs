/*
 * Retry and Reprint (PRD-15, PRD-17): each asks first, does nothing when cancelled, and changes
 * the jobs when confirmed.
 */
import { test, expect } from './support/fixtures.mjs';
import { allJobs, documentsOf, job, seededJobs } from './support/api.mjs';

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

  // The job fails again within moments, and the refresh that sees it clears the message
  // ('retry:started'). Hold the page's reads of this job until the message has been checked.
  // A failed job isn't polled, so nothing is in flight when the hold starts.
  let release;
  const held = new Promise((resolve) => { release = resolve; });
  const jobPath = `/api/jobs/${encodeURIComponent(failed.id)}`;
  const readsOfJob = (url) => url.pathname === jobPath || url.pathname.startsWith(`${jobPath}/`);
  await page.route(readsOfJob, async (route) => {
    if (route.request().method() === 'GET') await held;
    await route.continue();
  });

  let question;
  page.once('dialog', (dialog) => { question = dialog.message(); dialog.accept(); });
  await page.getByRole('button', { name: 'Retry' }).click();

  await expect(page.locator('.job-actions .action-message'))
    .toHaveText('Retry queued from step split-and-index.');
  expect(question).toBe(`Retry job ${failed.id} from the step that failed?`);
  release();
  // 'wait' lets the held handlers continue their requests first: a plain unroute() stops
  // intercepting at once, the held requests go on by themselves, and the handlers' continue()
  // then fails with "Route is already handled!".
  await page.unrouteAll({ behavior: 'wait' });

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
  // Not neighbours, so the first two documents in order wouldn't pass for them.
  const picked = [boxes.nth(0), boxes.nth(2)];
  const selectedIds = [];
  for (const box of picked) {
    await box.check();
    selectedIds.push(Number(await box.getAttribute('value')));
  }
  await expect(page.locator('.selection-count')).toHaveText('2 documents selected');

  let question;
  page.once('dialog', (dialog) => { question = dialog.message(); dialog.accept(); });
  const reprintRequest = page.waitForRequest((r) => r.method() === 'POST'
    && new URL(r.url()).pathname === '/api/documents/reprint');
  await page.getByRole('button', { name: 'Reprint', exact: true }).click();
  expect((await reprintRequest).postDataJSON().documentIds, 'the ids sent are the ones ticked')
    .toEqual([...selectedIds].sort((a, b) => a - b));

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

  // The new job holds copies of the ticked documents: same account and name.
  const who = (d) => `${d.properties.accountNumber} ${d.properties.name}`;
  const originals = (await documentsOf(request, source.id))
    .filter((d) => selectedIds.includes(d.id)).map(who).sort();
  const copies = (await documentsOf(request, childId)).map(who).sort();
  expect(originals).toHaveLength(2);
  expect(copies, 'the reprint holds the documents that were ticked').toEqual(originals);
});
