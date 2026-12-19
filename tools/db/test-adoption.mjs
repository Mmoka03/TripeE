// Real PostgreSQL, isolated Compose project. No developer .env or existing volumes.
import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import assert from 'node:assert/strict';

const project = 'tripee-migration-test-' + randomUUID();
const env = {
  ...process.env,
  COMPOSE_PROJECT_NAME: project,
  POSTGRES_USER: 'test_owner',
  POSTGRES_DB: 'tripee',
  POSTGRES_HOST_PORT: '0',
  POSTGRES_PASSWORD: randomUUID(),
  TRIPEE_DB_PASSWORD: randomUUID(),
};
const run = (exe, args, input, expectedError) => {
  const result = spawnSync(exe, args, { env, input, encoding: 'utf8' });
  if (result.error) throw result.error;
  const log = result.stdout + result.stderr;
  if (expectedError) {
    assert.notEqual(result.status, 0, 'unexpected success');
    assert.match(log, expectedError);
  } else assert.equal(result.status, 0, log);
  return result.stdout.trim();
};
const compose = (...args) =>
  run('docker', ['compose', '-p', project, '-f', 'infra/compose.yaml', ...args]);
const sql = (input) =>
  run(
    'docker',
    [
      'compose',
      '-p',
      project,
      '-f',
      'infra/compose.yaml',
      'exec',
      '-T',
      'db',
      'psql',
      '-XqAt',
      '-U',
      env.POSTGRES_USER,
      '-d',
      env.POSTGRES_DB,
      '-v',
      'ON_ERROR_STOP=1',
    ],
    input,
  );
const command = (name, expectedError) =>
  run(process.execPath, ['tools/db/flyway.mjs', name], undefined, expectedError);
const ddl = (name) => readFileSync('backend/db/migrations/' + name + '.sql', 'utf8');
try {
  compose('up', '-d', '--wait', 'db');
  // Verify that preflight, backup and Flyway all use the selected database.
  sql('CREATE DATABASE legacy;');
  env.POSTGRES_DB = 'legacy';
  // Old V3 volumes have no Flyway table. Seed data and a deliberately wrong V4 marker.
  sql(
    [
      'BEGIN; CREATE SCHEMA tripee;',
      ddl('V1__initial_schema'),
      ddl('V2__safety_reliability'),
      ddl('V3__content_illustration'),
      'CREATE TABLE tripee.schema_migration (version integer PRIMARY KEY,applied_at timestamptz NOT NULL DEFAULT now());',
      'INSERT INTO tripee.schema_migration(version) VALUES (2),(3),(4);',
      "INSERT INTO tripee.photo_cleanup_job(storage_key) VALUES ('legacy'); COMMIT;",
    ].join('\n'),
  );
  command('adopt', /Legacy V4 does not match/);
  assert.equal(sql("SELECT to_regclass('tripee.flyway_schema_history') IS NULL;"), 't');
  sql('DELETE FROM tripee.schema_migration WHERE version=4;');
  command('adopt');
  const history =
    "SELECT string_agg(version||':'||type,',' ORDER BY installed_rank) FROM tripee.flyway_schema_history WHERE success;";
  const first = sql(history);
  assert.match(first, /^3:BASELINE,4:SQL,5:SQL(,|$)/);
  assert.equal(
    sql(
      "SELECT failure_count,next_attempt_at IS NOT NULL FROM tripee.photo_cleanup_job WHERE storage_key='legacy';",
    ),
    '0|t',
  );
  sql(
    "UPDATE tripee.photo_cleanup_job SET failure_count=8,next_attempt_at=NULL WHERE storage_key='legacy';",
  );
  command('setup');
  assert.equal(sql(history), first);
  assert.equal(
    sql(
      "SELECT failure_count,next_attempt_at IS NULL FROM tripee.photo_cleanup_job WHERE storage_key='legacy';",
    ),
    '8|t',
  );
  assert.equal(
    sql("SELECT has_table_privilege('tripee_backend','tripee.flyway_schema_history','UPDATE');"),
    'f',
  );
  console.log('Legacy version rejection, adoption, data, grants and repeat run verified.');
} finally {
  compose('down', '--volumes');
}
