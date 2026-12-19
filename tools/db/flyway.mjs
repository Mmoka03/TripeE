import { spawnSync } from 'node:child_process';
import { closeSync, mkdirSync, openSync, readFileSync, statSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';

const infra = fileURLToPath(new URL('../../infra/', import.meta.url));
const command = process.argv[2];
if (!['setup', 'adopt', 'info', 'validate'].includes(command) || process.argv.length !== 3) {
  throw new Error('Use pnpm db:setup, db:adopt, db:info or db:validate.');
}

function compose(args, { input, output = 'inherit' } = {}) {
  const result = spawnSync('docker', ['compose', '-f', 'compose.yaml', ...args], {
    cwd: infra,
    stdio: [input ? 'pipe' : 'ignore', output, 'inherit'],
    input,
  });
  if (result.error) throw result.error;
  if (result.status !== 0) throw new Error('Docker Compose failed: ' + args[0]);
  return result.stdout?.toString().trim();
}

const flyway = (...args) => compose(['run', '--rm', '--no-deps', 'flyway', ...args]);
// Use the same Compose settings as Flyway, even if the running DB container
// was created with a different default database.
const client = (tool) => ['run', '--rm', '--no-deps', '-T', '--entrypoint', tool, 'db-provision'];

function adopt() {
  const version = compose([...client('psql'), '-XqAt', '-v', 'ON_ERROR_STOP=1'], {
    input: readFileSync(new URL('./legacy.sql', import.meta.url)),
    output: 'pipe',
  });
  if (!/^[1-4]$/.test(version)) throw new Error('Unrecognized legacy version');
  const dir = fileURLToPath(new URL('../../.local-archive/db-backups/', import.meta.url));
  mkdirSync(dir, { recursive: true, mode: 0o700 });
  const file = join(dir, 'before-flyway-v' + version + '-' + Date.now() + '.dump');
  const fd = openSync(file, 'wx', 0o600);
  try {
    compose([...client('pg_dump'), '-Fc'], { output: fd });
  } finally {
    closeSync(fd);
  }
  if (!statSync(file).size) throw new Error('Empty backup');
  console.log('Backup:', file);
  const backup = openSync(file, 'r');
  try {
    const check = spawnSync(
      'docker',
      ['compose', '-f', 'compose.yaml', ...client('pg_restore'), '--file=/dev/null'],
      {
        cwd: infra,
        stdio: [backup, 'ignore', 'inherit'],
      },
    );
    if (check.status !== 0) throw new Error('Could not read backup');
  } finally {
    closeSync(backup);
  }
  flyway('-baselineVersion=' + version, 'baseline');
}

if (command === 'setup') compose(['up', '-d', '--wait', '--no-recreate', 'db']);
if (command === 'adopt') adopt();
if (command === 'info' || command === 'validate') {
  flyway(command);
} else {
  flyway('migrate', 'validate');
  compose(['run', '--rm', '--no-deps', 'db-provision']);
}
