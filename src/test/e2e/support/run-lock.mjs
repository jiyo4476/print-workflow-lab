/*
 * One end-to-end run per checkout at a time. The launcher deletes target/e2e before each run, so
 * a second run in the same checkout would delete the first one's hot folders, work files and
 * results while it is still using them.
 *
 * Playwright's own process takes target/e2e.lock when it loads the config, before the web server
 * starts, and holds it until it exits: it is the one process Playwright never force-kills. The
 * lock is a directory, because mkdir either creates it or fails, atomically, on every platform.
 * Its `owner` file names the run (RUN_ID, which starts with that process's pid); the launcher
 * checks it before deleting anything. Its `container` file holds the id Docker gave this run's
 * database container, so every clean-up removes that container and no other, even one that
 * happens to have the same name.
 */
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { EXTERNAL_DB, RUN_ID, RUN_LOCK } from './env.mjs';

const OWNER = path.join(RUN_LOCK, 'owner');
const CONTAINER = path.join(RUN_LOCK, 'container');
/** The Docker daemon that issued the container id: another daemon can't vouch for it. */
const DAEMON = path.join(RUN_LOCK, 'daemon');
/**
 * Held while a stale lock is checked and removed. Only a takeover removes another run's lock, so
 * with one takeover at a time the lock removed is the one just found stale, never a newer run's.
 */
const TAKEOVER = `${RUN_LOCK}.takeover`;
/** A lock with no owner yet may be one another run is creating this instant. */
const OWNERLESS_GRACE_MS = 10_000;

/**
 * The file's text, or '' when it doesn't exist. Any other error (EACCES, say) is thrown: an
 * owner that can't be read is unknown, not absent, so nothing may be taken over or deleted.
 */
function read(file) {
  try {
    return fs.readFileSync(file, 'utf8').trim();
  } catch (error) {
    if (error.code === 'ENOENT') return '';
    throw error;
  }
}

function processIsAlive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (error) {
    return error.code === 'EPERM';
  }
}

/**
 * Removes the container with this Docker id; anything that isn't one is ignored. True once it is
 * gone (removed, or Docker has no such container), so the caller may drop the id; false while it
 * may still be running, and the id must be kept for the next clean-up.
 */
function removeContainer(id) {
  if (!/^[0-9a-f]{12,64}$/.test(id)) return true;
  // A different daemon would answer "no such container" for a database still running on the one
  // that created it, so the id is only dropped when the daemon is the recorded one.
  const recorded = read(DAEMON);
  if (!recorded || daemonId() !== recorded) return false;
  const result = spawnSync('docker', ['rm', '-f', id], { encoding: 'utf8' });
  return result.status === 0 || /no such container/i.test(result.stderr ?? '');
}

/** The id of the Docker daemon the docker CLI is talking to, or '' if it can't be read. */
function daemonId() {
  const result = spawnSync('docker', ['info', '--format', '{{.ID}}'], { encoding: 'utf8' });
  return result.status === 0 ? result.stdout.trim() : '';
}

/** True when the run with this id holds the lock. */
export function holdsRunLock(runId) {
  return read(OWNER) === runId;
}

/** The launcher records the container it created, for the run that holds the lock. */
export function recordContainer(runId, id) {
  if (!holdsRunLock(runId)) throw new Error(`${RUN_LOCK} is not held by run ${runId}`);
  fs.writeFileSync(DAEMON, daemonId());
  fs.writeFileSync(CONTAINER, id);
}

/** Removes the container this run's launcher created, if any; false if it may still exist. */
export function removeRunDatabase() {
  if (EXTERNAL_DB || !holdsRunLock(RUN_ID)) return true;
  return removeContainer(read(CONTAINER));
}

function release() {
  try {
    if (!holdsRunLock(RUN_ID)) return;
    if (!removeRunDatabase()) {
      // Keep the lock and its container id: the next run takes it over and removes the container.
      process.stderr.write(`could not remove the database container ${read(CONTAINER)}; the next`
        + ` end-to-end run will try again (or: docker rm -f ${read(CONTAINER)})\n`);
      return;
    }
    fs.rmSync(RUN_LOCK, { recursive: true, force: true });
  } catch (error) {
    // At exit there's no one to throw to: leave the lock, and say why.
    process.stderr.write(`could not release ${RUN_LOCK}: ${error.message}\n`);
  }
}

/**
 * Fails unless the lock is stale: its owner has exited, or it never got one. Returns false when
 * there is no lock any more, true when it is stale.
 */
function checkStale() {
  let created;
  try {
    created = fs.statSync(RUN_LOCK).mtimeMs;
  } catch (error) {
    if (error.code === 'ENOENT') return false; // released meanwhile: nothing to take over
    throw error;
  }
  const owner = read(OWNER);
  const ownerless = !owner && Date.now() - created < OWNERLESS_GRACE_MS;
  if (ownerless || processIsAlive(Number(owner.split('-')[0]))) {
    throw new Error(`another end-to-end run (${owner || 'starting'}) is using target/e2e in`
      + ` this checkout; wait for it to finish. If none is running, delete ${RUN_LOCK}.`);
  }
  return true;
}

/**
 * Removes a stale lock and the container it recorded, holding TAKEOVER so no other run can
 * replace the lock between the check and the removal. A run that finds TAKEOVER taken stops:
 * the run taking over will hold the checkout anyway.
 */
function takeOverStaleLock() {
  try {
    fs.mkdirSync(TAKEOVER);
  } catch (error) {
    if (error.code !== 'EEXIST') throw error;
    throw new Error(`another end-to-end run is taking over ${RUN_LOCK} in this checkout. If none`
      + ` is running, delete ${TAKEOVER}.`);
  }
  try {
    if (!checkStale()) return; // released, and maybe retaken, meanwhile: leave it alone
    const container = read(CONTAINER);
    if (!removeContainer(container)) {
      throw new Error(`could not remove the database container ${container} left by a stopped`
        + ` end-to-end run; is Docker running, on the same engine as that run? Remove it with`
        + ` docker rm -f ${container}.`);
    }
    fs.rmSync(RUN_LOCK, { recursive: true, force: true });
  } finally {
    fs.rmSync(TAKEOVER, { recursive: true, force: true });
  }
}

/**
 * Takes the lock for this run, or fails if another live run holds it. A lock left by a run that
 * was killed is taken over, and the database container it recorded is removed. Workers load the
 * config too, and skip this.
 */
export function holdRunLock() {
  if (process.env.TEST_WORKER_INDEX !== undefined || globalThis.printlabE2eLockHeld) return;
  fs.mkdirSync(path.dirname(RUN_LOCK), { recursive: true });
  for (let attempt = 1; attempt <= 2; attempt++) {
    try {
      fs.mkdirSync(RUN_LOCK);
    } catch (error) {
      if (error.code !== 'EEXIST') throw error;
      checkStale(); // fail fast, without TAKEOVER, when a live run holds it
      takeOverStaleLock();
      continue;
    }
    fs.writeFileSync(OWNER, RUN_ID);
    globalThis.printlabE2eLockHeld = true;
    process.once('exit', release);
    return;
  }
  throw new Error(`could not take ${RUN_LOCK}`);
}
