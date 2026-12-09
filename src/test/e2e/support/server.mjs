/*
 * Starts the app for the Playwright suite (playwright.config.mjs runs this as its webServer):
 *
 *   1. a fresh PRINTLAB_HOME in target/e2e/home, with the repository's config/ and workflows/;
 *   2. the seeded sample inputs in target/e2e/inputs (App generate / generate-afp);
 *   3. a throwaway PostgreSQL in Docker, unless PRINTLAB_E2E_DB_URL names a database;
 *   4. the WAR on Tomcat (cargo:run) on PRINTLAB_E2E_PORT, until Playwright stops it.
 *
 * The specs' seed project then drops the inputs into the hot folders.
 */
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import {
  DB_IMAGE, DB_PORT, EXTERNAL_DB, HOME, INPUTS, PORT, ROOT, SAMPLES,
} from './env.mjs';
import { holdsRunLock, recordContainer } from './run-lock.mjs';

/**
 * This run's container name, from playwright.config.mjs. Only a name env.mjs made is accepted,
 * so the argument can't name anything else; it ends with the run's id.
 */
const DB_CONTAINER = process.argv[2];
const RUN_ID = /^printlab-e2e-db-([0-9a-z-]+)$/.exec(DB_CONTAINER ?? '')?.[1];
if (!RUN_ID) {
  throw new Error('usage: node server.mjs printlab-e2e-db-<run id> (playwright.config.mjs passes it)');
}
/** The id Docker gave this run's container: what every clean-up removes, never a name. */
let containerId = null;

function removeOwnDatabase() {
  if (containerId) docker(['rm', '-f', containerId]);
}

const WINDOWS = process.platform === 'win32';
// An absolute path, quoted for the shell: cmd.exe may be set not to look in the working
// directory.
const MVNW = `"${path.join(ROOT, WINDOWS ? 'mvnw.cmd' : 'mvnw')}"`;

/**
 * A command line for the shell: needed on Windows to run a .cmd. Every part is this file's own
 * constant or a path under the repository, never outside input.
 */
function commandLine(command, args) {
  return [command, ...args].join(' ');
}

function run(command, args) {
  const line = commandLine(command, args);
  const result = spawnSync(line, { cwd: ROOT, stdio: 'inherit', shell: true });
  if (result.status !== 0) {
    throw new Error(`${line} exited with ${result.status}`);
  }
}

function docker(args, options) {
  return spawnSync('docker', args, { encoding: 'utf8', ...options });
}

function prepareHome() {
  fs.rmSync(path.dirname(HOME), { recursive: true, force: true });
  fs.mkdirSync(INPUTS, { recursive: true });
  fs.cpSync(path.join(ROOT, 'config'), path.join(HOME, 'config'), { recursive: true });
  fs.cpSync(path.join(ROOT, 'workflows'), path.join(HOME, 'workflows'), { recursive: true });
}

function generateInputs() {
  run(MVNW, ['-q', '-DskipTests', 'compile']);
  for (const sample of SAMPLES) {
    const out = path.join(INPUTS, sample.file);
    if (sample.content !== undefined) {
      fs.writeFileSync(out, sample.content);
    } else {
      const [command, count, ...rest] = sample.generate;
      // App writes relative to the working directory: keep the path free of spaces.
      const relative = path.relative(ROOT, out).split(path.sep).join('/');
      const execArgs = [command, count, relative, ...rest].join(' ');
      run(MVNW, ['-q', 'exec:java', `"-Dexec.args=${execArgs}"`]);
    }
    if (sample.ticket) {
      fs.writeFileSync(`${out}.jobprops`, sample.ticket);
    }
  }
}

async function startDatabase() {
  // Create, then start, and from then on use the id create printed: if the name is taken,
  // create fails and there is no id, so nothing is removed, here or in run-lock.mjs.
  const created = docker(['create', '--rm', '--name', DB_CONTAINER,
    '-e', 'POSTGRES_DB=printlab', '-e', 'POSTGRES_USER=printlab', '-e', 'POSTGRES_PASSWORD=printlab',
    '-p', `127.0.0.1:${DB_PORT}:5432`, DB_IMAGE], { stdio: ['ignore', 'pipe', 'inherit'] });
  const id = created.stdout?.trim().split('\n').at(-1) ?? '';
  if (created.status !== 0 || !/^[0-9a-f]{12,64}$/.test(id)) {
    throw new Error(`could not create the PostgreSQL container ${DB_CONTAINER}`);
  }
  containerId = id;
  recordContainer(RUN_ID, containerId);
  const started = docker(['start', containerId], { stdio: ['ignore', 'pipe', 'inherit'] });
  if (started.status !== 0) {
    // A port in use: this run's container was created but won't start. Another run's
    // container keeps the port and is never touched.
    removeOwnDatabase();
    throw new Error(`could not start PostgreSQL in Docker on port ${DB_PORT}; set`
      + ' PRINTLAB_E2E_DB_PORT to a free port, or PRINTLAB_E2E_DB_URL to an empty database.'
      + ' A run that was killed may have left its database running: `docker ps --filter'
      + ' name=printlab-e2e-db-` lists them, and `docker rm -f <name>` removes one.');
  }
  // TCP, not the socket: the image's first start runs its init scripts on a socket-only server.
  for (let attempt = 1; attempt <= 60; attempt++) {
    const ready = docker(['exec', containerId, 'pg_isready', '-h', '127.0.0.1', '-U', 'printlab',
      '-d', 'printlab']);
    if (ready.status === 0) {
      return {
        PRINTLAB_DB_URL: `jdbc:postgresql://127.0.0.1:${DB_PORT}/printlab`,
        PRINTLAB_DB_USER: 'printlab',
        PRINTLAB_DB_PASSWORD: 'printlab',
      };
    }
    await new Promise((resolve) => setTimeout(resolve, 1000));
  }
  // The clean-up below isn't installed yet, and --rm only acts once the container exits.
  removeOwnDatabase();
  throw new Error('PostgreSQL did not become ready');
}

function databaseSettings() {
  return {
    PRINTLAB_DB_URL: process.env.PRINTLAB_E2E_DB_URL,
    PRINTLAB_DB_USER: process.env.PRINTLAB_E2E_DB_USER || '',
    PRINTLAB_DB_PASSWORD: process.env.PRINTLAB_E2E_DB_PASSWORD || '',
  };
}

// target/e2e belongs to the run holding the lock (run-lock.mjs): never delete it for another.
if (!holdsRunLock(RUN_ID)) {
  throw new Error('target/e2e.lock is not held by this run: start the suite with `npm run e2e`');
}
prepareHome();
generateInputs();
const db = EXTERNAL_DB ? databaseSettings() : await startDatabase();

const tomcat = spawn(commandLine(MVNW, ['-q', '-DskipTests', 'package', 'cargo:run',
  `-Dtomcat.port=${PORT}`]), {
  cwd: ROOT,
  stdio: 'inherit',
  shell: true,
  env: { ...process.env, ...db, PRINTLAB_HOME: HOME, PRINTLAB_ALLOWED_HOSTS: '' },
});

function stop() {
  tomcat.kill();
  removeOwnDatabase();
}
process.on('SIGINT', stop);
process.on('SIGTERM', stop);
tomcat.on('exit', (code) => {
  removeOwnDatabase();
  process.exit(code ?? 1);
});
