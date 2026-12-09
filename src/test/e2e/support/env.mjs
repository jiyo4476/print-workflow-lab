/*
 * Settings shared by the Playwright config, the server launcher and the specs: where the app's
 * PRINTLAB_HOME lives for a run, its port and database, and the sample inputs every run feeds it.
 */
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../../..');
export const E2E_DIR = path.join(ROOT, 'target', 'e2e');
/** The app's PRINTLAB_HOME: made fresh by every run, never the repository's own folders. */
export const HOME = path.join(E2E_DIR, 'home');
/** Where the launcher writes the sample inputs before the app starts. */
export const INPUTS = path.join(E2E_DIR, 'inputs');
/** One run per checkout (run-lock.mjs): outside E2E_DIR, which each run deletes. */
export const RUN_LOCK = path.join(ROOT, 'target', 'e2e.lock');

export const PORT = Number(process.env.PRINTLAB_E2E_PORT || 8095);
export const BASE_URL = `http://localhost:${PORT}`;

/**
 * The launcher starts a throwaway PostgreSQL in Docker unless PRINTLAB_E2E_DB_URL names one,
 * which must then be an empty database the run may fill.
 */
export const EXTERNAL_DB = Boolean(process.env.PRINTLAB_E2E_DB_URL);
export const DB_PORT = Number(process.env.PRINTLAB_E2E_DB_PORT || 15432);
/**
 * One id per `npm run e2e`, made in Playwright's own process when its config loads this file.
 * It lives on globalThis, which belongs to that process: an environment variable could be
 * inherited, and two runs would then share one. The lock (run-lock.mjs) and teardown.mjs use
 * it in the same process, and the config hands the server launcher DB_CONTAINER, which carries
 * it, on its command line.
 */
globalThis.printlabE2eRunId ??= `${process.pid}-${Date.now().toString(36)}`;
export const RUN_ID = globalThis.printlabE2eRunId;
/** This run's own throwaway database container (when PRINTLAB_E2E_DB_URL is not set). */
export const DB_CONTAINER = `printlab-e2e-db-${RUN_ID}`;
/** The image docker-compose.yml and the Jenkinsfile use. */
export const DB_IMAGE =
  'postgres:17-alpine@sha256:742f40ea20b9ff2ff31db5458d127452988a2164df9e17441e191f3b72252193';

/**
 * The sample runs, one job each. `generate` is App's arguments (seeded, so every run gets the
 * same statements); `content` is a file written as is; `ticket` is its <input>.jobprops.
 * `device` is the hot folder under hotfolder/ (config/input-devices.yaml).
 */
export const SAMPLES = [
  {
    file: 'run-ok.pdf', device: 'pdf', generate: ['generate', '30', '0', '7'],
    ticket: 'customer=ACME\npriority=high\n',
  },
  { file: 'run-bad.pdf', device: 'pdf', generate: ['generate', '20', '4', '8'] },
  { file: 'run.afp', device: 'afp', generate: ['generate-afp', '15', '3', '42'] },
  {
    file: 'legacy.afp', device: 'afp-legacy',
    generate: ['generate-afp', '10', '0', '9', '--tle-names', 'legacy'],
  },
  { file: 'broken.pdf', device: 'pdf', content: 'not a pdf at all\n' },
  {
    file: 'xss.pdf', device: 'pdf', generate: ['generate', '3', '0', '7'],
    ticket: 'note=<img src=x onerror="window.__xss=1">\n',
  },
];

/** Bad addresses in the samples above (run-bad.pdf and run.afp): the exceptions queue. */
export const EXCEPTION_COUNT = 4 + 3;
