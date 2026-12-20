import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

// Linux CI runs on amd64, so pulling the image there cannot catch a missing Mac override.
export async function checkFlywayPlatform() {
  const read = (path) => readFile(new URL('../../' + path, import.meta.url), 'utf8');
  const compose = await read('infra/compose.yaml');
  const python = await read('backend/tools/run-postgres-tests.py');
  const image = 'redgate/flyway:12.4.0';
  const services = compose.split(/(?=^  [\w-]+:\s*$)/m);
  const flyway = services.find((block) => block.startsWith('  flyway:')) ?? '';
  assert.ok(flyway.includes('image: ' + image), 'Expected Flyway image in Compose');
  assert.match(flyway, /^    platform: linux\/amd64\s*$/m);
  assert.equal(compose.match(/^    platform:/gm)?.length, 1, 'Only Flyway needs a platform');

  const runs = python.split(/run\(\["docker", "run",/).slice(1);
  const options = runs.find((run) => run.includes(image))?.split(image)[0] ?? '';
  assert.match(options, /"--platform",\s*"linux\/amd64"/);
  assert.equal(python.match(/"--platform/g)?.length, 1, 'Keep PostgreSQL native in Python');
}
