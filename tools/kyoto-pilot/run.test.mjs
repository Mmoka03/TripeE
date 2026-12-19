import assert from 'node:assert/strict';
import test from 'node:test';
import { DatabaseSync } from 'node:sqlite';
import { initialize, report, run } from './run.mjs';
import { comparableContent, readOfficialSource, sources } from './sources.mjs';

test('관측 창 중복 실행·수동 실행·14일 종료를 결과와 함께 보존함', async (t) => {
  const db = new DatabaseSync(':memory:');
  t.after(() => db.close());
  initialize(db);
  let requests = 0;
  const download = async (source) => {
    requests++;
    return { digest: source.url, bytes: 10, status: 200 };
  };
  const tryRun = (iso, manual = false) => run(db, { now: new Date(iso), manual, download });
  await tryRun('2026-12-04T09:00:00+09:00');
  await tryRun('2026-12-04T09:30:00+09:00');
  assert.equal(requests, sources.length);
  await tryRun('2026-12-04T10:30:00+09:00', true);
  await tryRun('2026-12-04T21:00:00+09:00');
  await tryRun('2026-12-17T21:00:00+09:00');
  await tryRun('2026-12-18T00:00:00+09:00');
  assert.equal(requests, sources.length * 4);
  const result = report(db);
  assert.equal(result.automaticWindows, 3);
  assert.equal(result.manualRuns, 1);
  assert.equal(result.lastDayKst, '2026-12-17');
  assert.equal(result.totals.unchanged, sources.length * 3);
});

test('실패한 원문과 마지막 성공 시각을 분리함', async (t) => {
  const db = new DatabaseSync(':memory:');
  t.after(() => db.close());
  initialize(db);
  const now = new Date('2026-12-04T09:00:00+09:00');
  await run(db, { now, download: async () => ({ digest: 'baseline', bytes: 10 }) });
  await run(db, {
    now,
    manual: true,
    download: async () => {
      throw new Error('HTTP 404');
    },
  });
  const result = report(db);
  assert.equal(result.totals.failed, sources.length);
  assert.equal(result.totals.changed, 0);
  assert.equal(result.bySource[sources[0].url].lastSuccess, now.toISOString());
  assert.equal(result.bySource[sources[0].url].lastError, 'HTTP 404');
  assert.equal(result.reviews.filter((entry) => entry.kind === 'failed').length, sources.length);
});

test('기상청 교토 발행분의 정정은 포착하고 다른 발행처 변경은 제외함', () => {
  const entry = (name, title) =>
    '<entry><author><name>' + name + '</name></author><title>' + title + '</title></entry>';
  const feed = (kyoto, tokyo) =>
    Buffer.from(
      '<feed>' + entry('京都地方気象台', kyoto) + entry('東京都府中市', tokyo) + '</feed>',
    );
  const baseline = comparableContent('atom', feed('未解除', 'A'));
  assert.notEqual(comparableContent('atom', feed('解除', 'A')), baseline);
  assert.equal(comparableContent('atom', feed('未解除', 'B')), baseline);
  assert.throws(() => comparableContent('atom', Buffer.from('<html>error</html>')));
});

test('공식 PDF·HTML 형식을 확인하고 접근 안내의 시간 변경을 감지함', () => {
  const html = (time, script) =>
    Buffer.from(
      '<html><body>Time table from Kyoto Station for all passenger services: ' +
        time +
        '<script>' +
        script +
        '</script></body></html>',
    );
  assert.equal(
    comparableContent('html', html('08:30', 'a')),
    comparableContent('html', html('08:30', 'b')),
  );
  assert.notEqual(
    comparableContent('html', html('08:30', 'a')),
    comparableContent('html', html('08:35', 'a')),
  );
  assert.throws(() => comparableContent('pdf', Buffer.from('<html>file not found</html>')));
});

test('같은 판본의 304 응답은 재사용하고 처음부터 내용이 없는 응답은 실패 처리함', async (t) => {
  const source = sources[0];
  const previous = { digest: 'previous-hash', etag: '"v1"', parserVersion: 1 };
  let sentHeaders;
  t.mock.method(globalThis, 'fetch', async (_url, options) => {
    sentHeaders = options.headers;
    return new Response(null, { status: 304 });
  });
  const reused = await readOfficialSource(source, previous);
  assert.equal(sentHeaders['If-None-Match'], '"v1"');
  assert.equal(reused.digest, previous.digest);
  assert.equal(reused.bytes, 0);
  await assert.rejects(readOfficialSource(source), /HTTP 304/);
});
