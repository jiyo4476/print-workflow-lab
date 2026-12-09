/*
 * Removing this run's throwaway database, from Playwright's own process. The server launcher
 * removes it too, but Playwright can end the launcher with a forced kill (on Windows always, and
 * everywhere when the web server misses its startup timeout), and then the launcher's clean-up
 * never runs.
 */
import { spawnSync } from 'node:child_process';
import { DB_CONTAINER, EXTERNAL_DB } from './env.mjs';

/** Removes this run's container (named for this run only, so never another run's). */
export function removeRunDatabase() {
  if (!EXTERNAL_DB) {
    spawnSync('docker', ['rm', '-f', DB_CONTAINER], { stdio: 'ignore' });
  }
}

/**
 * Removes the container when Playwright's process exits. globalTeardown alone isn't enough:
 * Playwright registers it only after the web server has started, so a web server that fails
 * or times out skips it. Called from playwright.config.mjs; workers load that config too, and
 * they skip this, since they never own the database.
 */
export function removeRunDatabaseOnExit() {
  if (EXTERNAL_DB || process.env.TEST_WORKER_INDEX !== undefined) return;
  if (globalThis.printlabE2eExitHook) return;
  globalThis.printlabE2eExitHook = true;
  process.once('exit', removeRunDatabase);
}

/** Playwright's globalTeardown: the usual path, before the report is written. */
export default function teardown() {
  removeRunDatabase();
}
