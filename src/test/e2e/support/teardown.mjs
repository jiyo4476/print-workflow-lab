/*
 * Playwright's globalTeardown. On Windows Playwright ends the server launcher with a forced
 * kill, so its own clean-up never runs: remove the throwaway database here too.
 */
import { spawnSync } from 'node:child_process';
import { DB_CONTAINER, EXTERNAL_DB } from './env.mjs';

export default function teardown() {
  if (!EXTERNAL_DB) {
    spawnSync('docker', ['rm', '-f', DB_CONTAINER], { stdio: 'ignore' });
  }
}
