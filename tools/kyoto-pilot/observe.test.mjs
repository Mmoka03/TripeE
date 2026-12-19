import assert from 'node:assert/strict';
import { test } from 'node:test';
import { observe } from './observe.mjs';
import { comparableContent } from './sources.mjs';

const host = 'https://fixtures.invalid';
const morning = '2026-12-03T00:00:00Z';
const afternoon = '2026-12-03T06:00:00Z';

// A request counts even if the origin fails to deliver the document.
function mockOrigin(documents) {
  const reads = [];
  return {
    reads,
    readSource: async (url) => {
      reads.push(url);
      assert.ok(documents.has(url), 'unexpected origin URL: ' + url);
      const body = documents.get(url);
      if (body instanceof Error) throw body;
      return body;
    },
  };
}

function assertNoModelUsage({ stats }) {
  assert.equal(stats.modelCalls, 0);
  assert.equal(stats.inputTokens, 0);
  assert.equal(stats.outputTokens, 0);
}

function assertReviews({ reviews }, expected) {
  const actual = reviews.map(({ url, kind }) => [url, kind]).sort();
  assert.deepEqual(actual, expected.toSorted());
}

for (const [cityCount, distinctUrls] of [
  [100, 111],
  [1000, 1011],
  [3000, 3011],
]) {
  test(cityCount + ' cities share national and regional origins across two checks', async (t) => {
    const externalFetch = t.mock.method(globalThis, 'fetch', () => {
      throw new Error('Unexpected outbound fetch in fixture run');
    });
    const national = host + '/national';
    const documents = new Map([[national, 'national bulletin']]);
    const cities = Array.from({ length: cityCount }, (_, i) => {
      const region = host + '/region/' + (i % 10);
      const city = host + '/city/' + i;
      documents.set(region, 'regional bulletin for ' + region);
      documents.set(city, 'local bulletin for ' + city);
      return { id: 'city-' + i, sources: [national, region, city] };
    });
    const origin = mockOrigin(documents);
    const request = { cities, readSource: origin.readSource };

    const first = await observe({ ...request, now: morning });
    assert.equal(first.stats.citiesChecked, cityCount);
    assert.equal(first.stats.baselines, distinctUrls);
    assert.equal(first.stats.sourcesRead, distinctUrls);
    assert.equal(origin.reads.length, distinctUrls);
    assert.deepEqual(new Set(origin.reads), new Set(documents.keys()));
    assertReviews(first, []);

    const next = await observe({ ...request, now: afternoon, state: first.state });
    assert.equal(next.stats.citiesChecked, cityCount);
    assert.equal(next.stats.unchanged, distinctUrls);
    assert.equal(next.stats.sourcesRead, distinctUrls);
    const repeatedReads = origin.reads.slice(distinctUrls);
    assert.equal(repeatedReads.length, distinctUrls);
    assert.deepEqual(new Set(repeatedReads), new Set(documents.keys()));
    assertReviews(next, []);

    const capped = await observe({ ...request, now: '2026-12-03T12:00:00Z', state: next.state });
    assert.equal(capped.stats.citiesSkipped, cityCount);
    assert.equal(capped.stats.citiesChecked, 0);
    assert.equal(capped.stats.sourcesRead, 0);
    assertReviews(capped, []);
    assert.equal(origin.reads.length, distinctUrls * 2);
    for (const run of [first, next, capped]) assertNoModelUsage(run);
    assert.equal(externalFetch.mock.callCount(), 0);
    t.diagnostic(
      cityCount +
        ' cities; mock origin reads (two checks plus capped pass): ' +
        origin.reads.length,
    );
  });
}

test('one-character timetable correction, withdrawn warning and changed attachment enter review', async () => {
  const timetable = host + '/timetable';
  const warning = host + '/weather';
  const index = host + '/schedules';
  const pdf = host + '/schedule.pdf';
  const documents = new Map([
    [
      timetable,
      '<html><body>Kyoto airport timetable: the last bus departs at 21:30.</body></html>',
    ],
    [
      warning,
      '<feed><entry><author><name>京都地方気象台</name></author><title>京都府 大雨警報 発表</title></entry></feed>',
    ],
    [
      index,
      '<html><body>Kyoto airport flight schedules for this season. <a href="/schedule.pdf">Flight schedule</a></body></html>',
    ],
    [pdf, Buffer.from('%PDF-1.7\nFlight 10\n%%EOF')],
  ]);
  const origin = mockOrigin(documents);
  const cities = [{ id: 'kyoto', sources: [...documents.keys()] }];
  const formats = new Map([
    [timetable, 'html'],
    [warning, 'atom'],
    [index, 'html'],
    [pdf, 'pdf'],
  ]);
  const request = {
    cities,
    async readSource(url) {
      const bytes = Buffer.from(await origin.readSource(url));
      return comparableContent(formats.get(url), bytes);
    },
  };
  const baseline = await observe({ ...request, now: morning });

  documents.set(timetable, documents.get(timetable).replace('21:30', '21:31'));
  documents.set(warning, documents.get(warning).replace('発表', '解除'));
  documents.set(pdf, Buffer.from('%PDF-1.7\nFlight 11\n%%EOF'));
  const revised = await observe({ ...request, state: baseline.state, now: afternoon });
  assert.equal(revised.stats.changed, 3);
  assert.equal(revised.stats.unchanged, 1);
  assertReviews(revised, [
    [timetable, 'changed'],
    [warning, 'changed'],
    [pdf, 'changed'],
  ]);

  const repeat = await observe({ ...request, state: revised.state, now: '2026-12-04T00:00:00Z' });
  assertReviews(repeat, []);
  assert.equal(repeat.stats.unchanged, 4);
  assert.equal(origin.reads.length, 12);
  for (const run of [baseline, revised, repeat]) assertNoModelUsage(run);
});

test('failed checks consume the city quota, manual checks are separate, and midnight KST resets it', async () => {
  const url = host + '/kyoto';
  const documents = new Map([[url, 'schedule A']]);
  const origin = mockOrigin(documents);
  const cities = [{ id: 'kyoto', sources: [url] }];
  let state;
  async function run(now, manual = false) {
    const result = await observe({ state, cities, now, manual, readSource: origin.readSource });
    state = result.state;
    assertNoModelUsage(result);
    return result;
  }

  const baseline = await run('2026-12-03T14:50:00Z');
  assert.equal(baseline.stats.baselines, 1);
  documents.set(url, new Error('unavailable'));
  const failed = await run('2026-12-03T14:52:00Z');
  assert.equal(failed.stats.failed, 1);
  assertReviews(failed, [[url, 'failed']]);
  assert.equal((await run('2026-12-03T14:54:00Z')).stats.citiesSkipped, 1);
  assert.equal(origin.reads.length, 2);

  documents.set(url, 'schedule A');
  const recovered = await run('2026-12-03T14:55:00Z', true);
  assertReviews(recovered, [[url, 'recovered']]);
  assert.equal(recovered.stats.baselines, 0);
  assert.equal(recovered.stats.changed, 0);
  assert.equal((await run('2026-12-03T14:59:59Z')).stats.citiesSkipped, 1);
  assert.equal(origin.reads.length, 3);

  const manual = await run('2026-12-03T15:00:00Z', true);
  assert.equal(manual.stats.unchanged, 1);
  assert.equal((await run('2026-12-03T15:00:01Z')).stats.citiesChecked, 1);
  assert.equal((await run('2026-12-03T15:00:02Z')).stats.citiesChecked, 1);
  assert.equal((await run('2026-12-03T15:00:03Z')).stats.citiesSkipped, 1);
  assert.equal(origin.reads.length, 6);
});

test('saved city quotas apply to numeric IDs after reload while a new city can still read shared sources', async () => {
  const common = host + '/common';
  const local = host + '/local';
  const origin = mockOrigin(
    new Map([
      [common, 'common schedule'],
      [local, 'local schedule'],
    ]),
  );
  const existing = { id: 10, sources: [common] };
  const request = { cities: [existing], readSource: origin.readSource };
  const first = await observe({ ...request, now: morning });
  const second = await observe({
    ...request,
    state: JSON.parse(JSON.stringify(first.state)),
    now: afternoon,
  });
  const third = await observe({
    ...request,
    state: JSON.parse(JSON.stringify(second.state)),
    now: '2026-12-03T12:00:00Z',
    cities: [existing, { id: 11, sources: [common, local] }],
  });
  assert.equal(third.stats.citiesChecked, 1);
  assert.equal(third.stats.citiesSkipped, 1);
  assert.equal(third.stats.baselines, 1);
  assert.equal(third.stats.unchanged, 1);
  assert.deepEqual(origin.reads.slice(2).sort(), [common, local].sort());
  assertReviews(third, []);
});

test('a source restored with different content records both recovery and a change for review', async () => {
  const url = host + '/kyoto';
  const documents = new Map([[url, 'last departure 21:30']]);
  const origin = mockOrigin(documents);
  const request = { cities: [{ id: 'kyoto', sources: [url] }], readSource: origin.readSource };
  const baseline = await observe({ ...request, now: morning });
  documents.set(url, new Error('unavailable'));
  const failed = await observe({ ...request, state: baseline.state, now: afternoon });
  documents.set(url, 'last departure 21:31');
  const restored = await observe({ ...request, state: failed.state, now: '2026-12-04T00:00:00Z' });
  assertReviews(restored, [
    [url, 'recovered'],
    [url, 'changed'],
  ]);
  assert.equal(restored.stats.changed, 1);
  assert.equal(restored.stats.baselines, 0);
  assert.deepEqual(origin.reads, [url, url, url]);
  assertNoModelUsage(restored);
});
