/*
 * Playwright's globalTeardown: removes this run's database container before the report is
 * written. It isn't the only clean-up: Playwright registers it only once the web server has
 * started, so the lock's exit hook (run-lock.mjs) removes the container too, by the id the
 * launcher recorded.
 */
import { removeRunDatabase } from './run-lock.mjs';

export default function teardown() {
  removeRunDatabase();
}
