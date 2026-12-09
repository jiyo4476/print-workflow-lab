/*
 * The `seed` project, which every spec depends on: drops the sample runs the launcher wrote into
 * the hot folders of the app's PRINTLAB_HOME and waits until each one's job has finished.
 */
import fs from 'node:fs';
import path from 'node:path';
import { test, expect } from '@playwright/test';
import { HOME, INPUTS, SAMPLES } from './support/env.mjs';
import { allJobs } from './support/api.mjs';

test('the sample runs become one finished job each', async ({ request }) => {
  test.setTimeout(180_000);
  expect(await allJobs(request), 'the run needs an empty database').toEqual([]);

  for (const sample of SAMPLES) {
    const folder = path.join(HOME, 'hotfolder', sample.device);
    fs.mkdirSync(folder, { recursive: true });
    // The ticket first: it travels with the input only if it is there when the input is claimed.
    if (sample.ticket) {
      fs.copyFileSync(path.join(INPUTS, `${sample.file}.jobprops`),
        path.join(folder, `${sample.file}.jobprops`));
    }
    fs.copyFileSync(path.join(INPUTS, sample.file), path.join(folder, sample.file));
  }

  const names = SAMPLES.map((s) => s.file).sort();
  await expect.poll(async () => (await allJobs(request))
    .filter((j) => j.state === 'COMPLETE' || j.state === 'ERROR')
    .map((j) => j.properties.inputFileName)
    .sort(), { timeout: 150_000 }).toEqual(names);
});
