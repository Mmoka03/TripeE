import { project } from './project.mjs';
// 기존 100개 도시 예시를 조회만 하여 DB·공개/관리자 API와 가벼운 로컬 응답 시간을 확인함.
import assert from 'node:assert/strict';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { localOrigin, client } from './client.mjs';

const root = fileURLToPath(new URL('../../', import.meta.url));
const data = JSON.parse(
  await readFile(new URL('../dev-data/city-examples-100.json', import.meta.url), 'utf8'),
);
const receipt = JSON.parse(
  await readFile(
    new URL('../../.local-archive/city-examples-100-import.json', import.meta.url),
    'utf8',
  ),
);
const origin = localOrigin();
assert.equal(origin.origin, receipt.origin);
assert.equal(data.cities.length, 100);
assert.equal(Object.keys(receipt.cities).length, 100);
const credentialsPath = process.env.TRIPEE_REVIEW_CREDENTIALS;
assert.ok(credentialsPath, 'TRIPEE_REVIEW_CREDENTIALS에 검수 계정 파일을 지정해야 함');
const credentials = JSON.parse(await readFile(credentialsPath, 'utf8'));
const checks = [],
  requests = [],
  timings = {};
let loggedIn = false,
  failure = null,
  summary = {};
const check = (label) => {
  checks.push(label);
  console.log(`PASS ${label}`);
};
async function transport(path, options = {}) {
  const started = performance.now();
  const response = await fetch(new URL(path, origin), {
    ...options,
    redirect: 'error',
    signal: AbortSignal.timeout(30000),
  });
  const text = await response.text();
  const result = {
    status: response.status,
    data: text ? JSON.parse(text) : null,
    bytes: Buffer.byteLength(text),
    contentType: response.headers.get('content-type'),
  };
  const durationMs = performance.now() - started;
  requests.push({
    method: options.method || 'GET',
    path,
    status: response.status,
    durationMs: Math.round(durationMs * 100) / 100,
  });
  return { response, text, ...result };
}
const api = client(origin, requests);
async function get(path) {
  const result = await transport(`/api/v1${path}`);
  assert.equal(result.status, 200, path);
  assert.ok(result.contentType?.includes('application/json'));
  return result.data;
}
function dbSnapshot() {
  const result = spawnSync(
    'docker',
    [
      'compose',
      '-p',
      project,
      '-f',
      'infra/compose.yaml',
      '--env-file',
      'infra/.env',
      'exec',
      '-T',
      'db',
      'sh',
      '-c',
      'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"',
    ],
    {
      cwd: root,
      encoding: 'utf8',
      maxBuffer: 4 * 1024 * 1024,
      input: `BEGIN READ ONLY;
      SELECT json_build_object('examples',(SELECT coalesce(json_agg(q),'[]') FROM (
        SELECT c.id::text,c.visibility,c.published_revision_id::text AS published,k.code,
          r.name_ko AS "nameKo",r.name_en AS "nameEn",r.latitude::float8 AS latitude,
          r.longitude::float8 AS longitude,r.tagline
        FROM tripee.city c JOIN tripee.country k ON k.id=c.country_id
        JOIN tripee.city_revision r ON r.id=c.draft_revision_id
        WHERE r.tagline LIKE '[city-examples-v1:%' ORDER BY c.id) q),
        'cityIds',(SELECT json_agg(id::text ORDER BY id) FROM tripee.city),
        'locks',(SELECT count(*) FROM tripee.city_edit_lock),
        'countries',(SELECT count(*) FROM tripee.country)); COMMIT;`,
    },
  );
  assert.equal(result.status, 0, 'Docker 검수 DB 조회 실패');
  return JSON.parse(result.stdout.trim());
}
async function adminPages(filters = {}) {
  const items = [],
    cursors = new Set();
  let cursor = null,
    pages = 0;
  do {
    const query = new URLSearchParams({ ...filters, limit: '20' });
    if (cursor) query.set('cursor', cursor);
    const { data: page } = await api.request(`/admin/cities?${query}`);
    items.push(...page.items);
    cursor = page.nextCursor;
    assert.ok(++pages <= 100, '페이지 수 초과');
    if (cursor) {
      assert.ok(!cursors.has(cursor), '반복 커서');
      cursors.add(cursor);
    }
  } while (cursor);
  assert.equal(new Set(items.map((c) => c.id)).size, items.length, '페이지 간 중복');
  return { items, pages };
}
const stats = (samples) => {
  const sorted = [...samples].sort((a, b) => a - b),
    round = (n) => Math.round(n * 100) / 100;
  return {
    samples: sorted.length,
    p50Ms: round(sorted[Math.ceil(sorted.length * 0.5) - 1]),
    p95Ms: round(sorted[Math.ceil(sorted.length * 0.95) - 1]),
    maxMs: round(sorted.at(-1)),
  };
};
async function measure(action) {
  const samples = [];
  for (let i = 0; i < 23; i++) {
    const start = performance.now();
    await action();
    if (i >= 3) samples.push(performance.now() - start);
  }
  return stats(samples);
}
try {
  const before = dbSnapshot();
  assert.equal(before.examples.length, 100);
  for (const city of data.cities) {
    const row = before.examples.find((r) => r.id === receipt.cities[city.fixtureKey].id);
    assert.ok(row, city.fixtureKey);
    assert.equal(row.visibility, 'PREPARING');
    assert.equal(row.published, null);
    assert.equal(row.code, city.country.code);
    assert.equal(row.nameKo, city.nameKo);
    assert.equal(row.nameEn, city.nameEn);
    assert.equal(row.latitude, city.coordinates.latitude);
    assert.equal(row.longitude, city.coordinates.longitude);
    assert.equal(row.tagline, city.tagline);
  }
  check('Docker DB의 도시 예시 100개·이름·국가·좌표·준비 중 상태 일치');
  const visible = (await get('/cities')).items;
  assert.equal(new Set(visible.map((c) => c.id)).size, visible.length);
  for (const city of data.cities) {
    const id = receipt.cities[city.fixtureKey].id,
      found = visible.find((c) => c.id === id);
    assert.ok(found);
    assert.equal(found.nameKo, city.nameKo);
    assert.equal(found.nameEn, city.nameEn);
    assert.equal(found.country.code, city.country.code);
    assert.equal(found.visibility, 'PREPARING');
    assert.deepEqual(found.coordinates, city.coordinates);
  }
  check('공개 지도 목록의 예시 100개 누락·중복 없음');
  for (const [index, city] of data.cities.entries()) {
    const id = receipt.cities[city.fixtureKey].id,
      detail = await get(`/cities/${id}`);
    assert.equal(detail.nameKo, city.nameKo);
    assert.equal(detail.visibility, 'PREPARING');
    assert.deepEqual(detail.coordinates, city.coordinates);
    assert.equal(detail.message, '도시 정보를 준비 중이에요.');
    for (const term of [city.nameKo, city.nameEn]) {
      const result = await get(`/search?${new URLSearchParams({ q: term, limit: '20' })}`);
      assert.ok(
        result.items.some((x) => x.type === 'CITY' && x.city.id === id),
        `${term} 검색 누락`,
      );
    }
    if ((index + 1) % 25 === 0) console.log(`도시 상세·한국어/영어 검색 ${index + 1}/100 확인`);
  }
  check('100개 도시 전체 상세·한국어 검색 100회·영어 검색 100회');
  const countries = [...new Map(data.cities.map((c) => [c.country.code, c.country])).values()];
  for (const country of countries) {
    const expected = visible
      .filter((c) => c.country.code === country.code)
      .map((c) => c.id)
      .sort();
    const filtered = (await get(`/cities?countryCode=${country.code}`)).items;
    assert.deepEqual(filtered.map((c) => c.id).sort(), expected);
    const result = await get(`/search?${new URLSearchParams({ q: country.nameKo, limit: '20' })}`);
    const match = result.items.find((x) => x.type === 'COUNTRY' && x.country.code === country.code);
    assert.ok(match, `${country.code} 국가 검색 누락`);
    assert.equal(match.visibleCityCount, expected.length);
  }
  check('53개국 전체 도시 필터·국가 검색의 도시 수 일치');
  assert.equal((await get('/search?q=없는도시검수XYZ')).items.length, 0);
  assert.equal((await get('/cities?countryCode=ZZ')).items.length, 0);
  const absent = await transport('/api/v1/cities/9223372036854775807');
  assert.equal(absent.status, 404);
  const anonymous = await transport('/api/v1/admin/cities');
  assert.equal(anonymous.status, 401);
  assert.equal(anonymous.data.code, 'AUTH_REQUIRED');
  check('빈 검색·빈 국가·없는 도시 404·미인증 관리자 401');
  await api.login(credentials.loginA, credentials.password);
  loggedIn = true;
  const all = await adminPages();
  assert.deepEqual(all.items.map((c) => c.id).sort(), [...before.cityIds].sort());
  const preparing = await adminPages({ visibility: 'PREPARING' });
  const expectedIds = Object.values(receipt.cities)
    .map((c) => c.id)
    .sort();
  assert.deepEqual(preparing.items.map((c) => c.id).sort(), expectedIds);
  const { data: first } = await api.request('/admin/cities?limit=20&visibility=PREPARING');
  await assert.rejects(
    api.request(
      `/admin/cities?${new URLSearchParams({ limit: '20', visibility: 'HIDDEN', cursor: first.nextCursor })}`,
    ),
    { status: 400, code: 'INVALID_QUERY' },
  );
  check('관리자 전체/준비 중 페이지 이동의 중복·누락 없음과 다른 조건 커서 거부');
  for (const city of data.cities.filter((c) =>
    ['Seoul', 'Paris', 'New York', 'Cape Town', 'Sydney'].includes(c.nameEn),
  )) {
    const { data: result } = await api.request(
      `/admin/cities?${new URLSearchParams({ q: city.nameKo, visibility: 'PREPARING' })}`,
    );
    assert.ok(result.items.some((c) => c.id === receipt.cities[city.fixtureKey].id));
  }
  check('관리자 대표 5개 도시 검색');
  timings.publicList = await measure(() => get('/cities'));
  timings.adminPage = await measure(() => api.request('/admin/cities?limit=20'));
  timings.search = await measure(() => get('/search?q=서울'));
  const seoulId = receipt.cities[data.cities.find((c) => c.nameEn === 'Seoul').fixtureKey].id;
  timings.preparingDetail = await measure(() => get(`/cities/${seoulId}`));
  check('목록·관리자 첫 페이지·검색·준비 중 상세의 순차 응답 측정');
  const samples = [],
    start = performance.now();
  await Promise.all(
    Array.from({ length: 10 }, async () => {
      for (let n = 0; n < 10; n++) {
        const started = performance.now();
        assert.equal((await get('/cities')).items.length, visible.length);
        samples.push(performance.now() - started);
      }
    }),
  );
  timings.concurrentList = {
    ...stats(samples),
    concurrency: 10,
    totalMs: Math.round((performance.now() - start) * 100) / 100,
  };
  check('동시 요청 10개·총 100회 지도 목록 응답 오류 없음');
  const after = dbSnapshot();
  assert.deepEqual(after.examples, before.examples);
  assert.deepEqual(after.cityIds, before.cityIds);
  check('조회 검수 전후 예시 100개와 도시 ID 집합 불변');
  summary = {
    exampleCities: 100,
    visibleCities: visible.length,
    adminCities: all.items.length,
    adminPages: all.pages,
    preparingPages: preparing.pages,
    countries: countries.length,
    detailChecks: 100,
    koreanSearches: 100,
    englishSearches: 100,
    dbLocks: after.locks,
  };
} catch (error) {
  failure = error.message;
  console.error(`FAIL ${failure}`);
  process.exitCode = 1;
} finally {
  if (loggedIn) {
    try {
      await api.logout();
    } catch {
      failure ||= '검수 로그아웃 실패';
      process.exitCode = 1;
    }
  }
  await mkdir(new URL('../../.local-archive/', import.meta.url), { recursive: true });
  await writeFile(
    new URL('../../.local-archive/city-examples-review-result.json', import.meta.url),
    JSON.stringify(
      {
        origin: origin.origin,
        checks,
        failure,
        summary,
        timings,
        requests,
        limits:
          '로컬 API 측정. 브라우저 렌더링/FPS·모바일·사진/완성 상세·운영 부하 검사를 대신하지 않음.',
      },
      null,
      2,
    ),
  );
  console.log(JSON.stringify({ checks: checks.length, failure, summary, timings }));
}
