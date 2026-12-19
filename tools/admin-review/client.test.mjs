import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

for (const script of [
  'run-live',
  'run-validation',
  'run-pagination',
  'run-city-examples',
  '../dev-data/import-city-examples',
]) {
  test(script + ' runs independently of the UI', async () => {
    const code = await readFile(new URL(script + '.mjs', import.meta.url), 'utf8');
    assert.doesNotMatch(code, /frontend\//);
  });
}
test('login renews CSRF and writes preserve lock and version headers', async () => {
  const { createAdminApi } = await import('./client.mjs');
  let issued = 0;
  const api = createAdminApi(async (path, { headers, method }) => {
    if (path.endsWith('/csrf'))
      return Response.json({ headerName: 'X-CSRF', token: String(++issued) });
    if (method === 'POST') assert.equal(headers['X-CSRF'], '1');
    if (method === 'PUT') {
      assert.equal(headers['X-CSRF'], '2');
      assert.equal(headers['If-Match'], '"v1"');
      assert.equal(headers['X-Edit-Lock-Token'], 'lease');
      return Response.json({ code: 'STALE' }, { status: 412 });
    }
    return Response.json({});
  });
  await api.login('a', 'b');
  await assert.rejects(
    api.request('/admin/test', { method: 'PUT', etag: '"v1"', token: 'lease' }),
    { status: 412, code: 'STALE' },
  );
});

test('review accepts only local HTTP origins without credentials or paths', async () => {
  const { localOrigin } = await import('./client.mjs');
  assert.equal(localOrigin('http://127.0.0.1:8080').port, '8080');
  for (const value of [
    'https://localhost',
    'http://example.org',
    'http://user@localhost',
    'http://localhost/path',
    'http://localhost/?x',
  ])
    assert.throws(() => localOrigin(value));
});
