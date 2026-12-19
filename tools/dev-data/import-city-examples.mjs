import { project } from '../admin-review/project.mjs';
// 전용 Docker 검수 DB에 100개 도시를 추가함. 기존 도시의 콘텐츠를 덮어쓰지 않음.
import assert from 'node:assert/strict';
import { readFile, writeFile, mkdir, rmdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { localOrigin, client } from '../admin-review/client.mjs';

const root = fileURLToPath(new URL('../../', import.meta.url));
const data = JSON.parse(
  await readFile(new URL('./city-examples-100.json', import.meta.url), 'utf8'),
);
assert.equal(data.cities.length, 100);
assert.equal(new Set(data.cities.map((c) => c.fixtureKey)).size, 100);
assert.equal(data.visibility, 'PREPARING');
for (const city of data.cities) {
  assert.match(city.country.code, /^[A-Z]{2}$/);
  assert.match(city.fixtureKey, /^ne-[0-9]+$/);
  assert.ok(city.nameKo && city.nameEn && city.tagline.length <= 200);
  assert.ok(
    Number.isFinite(city.coordinates.latitude) && Math.abs(city.coordinates.latitude) <= 90,
  );
  assert.ok(
    Number.isFinite(city.coordinates.longitude) && Math.abs(city.coordinates.longitude) <= 180,
  );
}
const origin = localOrigin();
const credentialPath = process.env.TRIPEE_REVIEW_CREDENTIALS;
assert.ok(credentialPath, 'TRIPEE_REVIEW_CREDENTIALS에 기존 검수 계정 파일을 지정해야 함');
const credentials = JSON.parse(await readFile(credentialPath, 'utf8'));
const archive = new URL('../../.local-archive/', import.meta.url);
await mkdir(archive, { recursive: true });
const receiptFile = new URL('city-examples-100-import.json', archive);
const lockDirectory = new URL('city-examples-100-import.lock', archive);
await mkdir(lockDirectory).catch(() => {
  throw new Error('다른 도시 예시 등록 작업 또는 이전 잠금을 확인해야 함.');
});
const literal = (value) => `'${String(value).replaceAll("'", "''")}'`;
function sql(statement) {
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
    { cwd: root, input: statement, encoding: 'utf8', maxBuffer: 4 * 1024 * 1024 },
  );
  if (result.error || result.status !== 0) throw new Error('전용 검수 DB 조회·사전 준비에 실패함.');
  return result.stdout.trim();
}
const rows = (statement) =>
  JSON.parse(
    sql(`BEGIN READ ONLY; SELECT coalesce(json_agg(q),'[]') FROM (${statement}) q; COMMIT;`),
  );
const api = client(origin);
let receipt = { datasetId: data.datasetId, origin: origin.origin, cities: {} };
const persist = () => writeFile(receiptFile, JSON.stringify(receipt, null, 2));
let loggedIn = false,
  lease = null,
  currentCityId = null;
const counts = { created: 0, resumed: 0, reused: 0 };
async function publicListTiming() {
  const times = [];
  let itemCount = 0,
    bytes = 0;
  // 첫 3회는 준비 호출이며 이후 20회의 로컬 HTTP 본문 수신+JSON 파싱 시간을 측정함.
  for (let i = 0; i < 23; i++) {
    const started = performance.now();
    const response = await fetch(new URL('/api/v1/cities', origin), {
      signal: AbortSignal.timeout(30000),
    });
    assert.equal(response.status, 200);
    const text = await response.text();
    itemCount = JSON.parse(text).items.length;
    bytes = Buffer.byteLength(text);
    if (i >= 3) times.push(performance.now() - started);
  }
  times.sort((a, b) => a - b);
  const round = (n) => Math.round(n * 100) / 100;
  return {
    itemCount,
    bytes,
    samples: times.length,
    p50Ms: round(times[9]),
    p95Ms: round(times[18]),
    maxMs: round(times[19]),
  };
}
try {
  if (existsSync(receiptFile)) {
    receipt = JSON.parse(await readFile(receiptFile, 'utf8'));
    assert.equal(receipt.datasetId, data.datasetId);
    assert.equal(receipt.origin, origin.origin);
  }
  await api.login(credentials.loginA, credentials.password);
  loggedIn = true;
  // Docker와 백엔드가 같은 DB를 가리키는지 기존 도시와 국가를 대조함.
  const anchor =
    rows(`SELECT c.id::text, c.visibility, k.code, coalesce(p.name_ko,d.name_ko) AS name,
    c.draft_revision_id::text AS draft FROM tripee.city c JOIN tripee.country k ON k.id=c.country_id
    LEFT JOIN tripee.city_revision p ON p.id=c.published_revision_id
    LEFT JOIN tripee.city_revision d ON d.id=c.draft_revision_id ORDER BY c.id DESC LIMIT 1`)[0];
  assert.ok(anchor, '기존 검수 도시가 있는 전용 DB에서만 실행함.');
  const { data: anchorApi } = await api.request(`/admin/cities/${anchor.id}`);
  assert.equal(anchorApi.country.code, anchor.code);
  assert.equal(anchorApi.nameKo, anchor.name);
  assert.equal(anchorApi.visibility, anchor.visibility);
  assert.equal(anchorApi.draftRevisionId, anchor.draft);
  const dbCountries = rows('SELECT id::text,code FROM tripee.country ORDER BY id');
  const { data: countryApi } = await api.request('/admin/countries');
  assert.deepEqual(
    countryApi.items
      .map((c) => ({ id: c.id, code: c.code }))
      .sort((a, b) => a.code.localeCompare(b.code)),
    dbCountries.sort((a, b) => a.code.localeCompare(b.code)),
  );
  receipt.beforeTiming ||= await publicListTiming();
  receipt.beforeCounts ||= rows(`SELECT (SELECT count(*) FROM tripee.city)::int AS cities,
    (SELECT count(*) FROM tripee.country)::int AS countries`)[0];
  await persist();
  // 국가 사전만 SQL로 보충하며 기존 국가 이름과 ID는 변경하지 않음.
  const countries = [...new Map(data.cities.map((c) => [c.country.code, c.country])).values()];
  const missingCountries = countries.filter((c) => !dbCountries.some((r) => r.code === c.code));
  if (missingCountries.length)
    sql(`BEGIN; INSERT INTO tripee.country(code,name_ko,name_en) VALUES ${missingCountries
      .map((c) => `(${literal(c.code)},${literal(c.nameKo)},${literal(c.nameEn)})`)
      .join(',')}
      ON CONFLICT(code) DO NOTHING; COMMIT;`);
  const countryIds = new Map(
    (await api.request('/admin/countries')).data.items.map((c) => [c.code, c.id]),
  );
  const dbCountryIds = rows('SELECT id::text,code FROM tripee.country');
  for (const c of countries)
    assert.equal(countryIds.get(c.code), dbCountryIds.find((r) => r.code === c.code)?.id);
  const existingSource = rows(
    `SELECT id::text FROM tripee.source_document WHERE url=${literal(data.source.url)} ORDER BY id LIMIT 1`,
  )[0];
  receipt.sourceDocumentId =
    existingSource?.id ||
    (
      await api.request('/admin/source-documents', {
        method: 'POST',
        body: { title: data.source.title, url: data.source.url, publisher: 'Natural Earth' },
      })
    ).data.id;
  for (const [index, city] of data.cities.entries()) {
    const bound = receipt.cities[city.fixtureKey];
    const existing =
      rows(`SELECT c.id::text,c.visibility,c.published_revision_id::text AS published,
      r.name_ko AS "nameKo",r.name_en AS "nameEn",r.latitude::float8 AS latitude,r.longitude::float8 AS longitude,
      r.tagline,k.code FROM tripee.city c JOIN tripee.city_revision r ON r.id=coalesce(c.published_revision_id,c.draft_revision_id)
      JOIN tripee.country k ON k.id=c.country_id WHERE ${bound ? `c.id=${literal(bound.id)}` : `r.tagline=${literal(city.tagline)}`}`);
    assert.ok(existing.length <= 1, '같은 예시 자료가 중복되어 자동 등록을 중단함.');
    if (bound)
      assert.equal(existing.length, 1, '기존 등록 도시의 삭제·DB 교체 여부를 확인해야 함.');
    let record = existing[0];
    if (record) {
      assert.equal(record.code, city.country.code);
      assert.equal(record.nameKo, city.nameKo);
      assert.equal(record.nameEn, city.nameEn);
      assert.equal(record.tagline, city.tagline);
      assert.equal(record.latitude, city.coordinates.latitude);
      assert.equal(record.longitude, city.coordinates.longitude);
      assert.equal(record.published, null, '게시된 도시를 자동 변경하지 않음.');
      if (bound?.prepared)
        assert.equal(record.visibility, 'PREPARING', '수동 변경된 상태를 자동 복구하지 않음.');
      counts[record.visibility === 'PREPARING' ? 'reused' : 'resumed']++;
    } else {
      const { data: created } = await api.request('/admin/cities', {
        method: 'POST',
        body: {
          countryId: countryIds.get(city.country.code),
          nameKo: city.nameKo,
          nameEn: city.nameEn,
          coordinates: city.coordinates,
          tagline: city.tagline,
        },
      });
      record = { id: created.city.id, visibility: created.city.visibility };
      counts.created++;
    }
    receipt.cities[city.fixtureKey] = {
      id: record.id,
      nameKo: city.nameKo,
      prepared: record.visibility === 'PREPARING',
    };
    await persist();
    if (record.visibility !== 'PREPARING') {
      assert.equal(record.visibility, 'HIDDEN');
      currentCityId = record.id;
      const path = `/admin/cities/${record.id}`;
      const { data: acquired } = await api.request(`${path}/edit-lock`, {
        method: 'POST',
        body: { editorInstanceId: crypto.randomUUID() },
      });
      lease = acquired.leaseToken;
      const current = await api.request(path);
      await api.request(path, {
        method: 'PATCH',
        token: lease,
        etag: current.etag,
        body: { visibility: 'PREPARING' },
      });
      await api.request(`${path}/edit-lock`, { method: 'DELETE', token: lease });
      lease = null;
      receipt.cities[city.fixtureKey].prepared = true;
      await persist();
    }
    if ((index + 1) % 20 === 0) console.log(`도시 예시 ${index + 1}/100 확인 완료`);
  }
  const response = await fetch(new URL('/api/v1/cities', origin));
  assert.equal(response.status, 200);
  const publicList = (await response.json()).items;
  for (const city of data.cities) {
    const found = publicList.find((c) => c.id === receipt.cities[city.fixtureKey].id);
    assert.ok(found, `${city.nameKo} 지도 목록 누락`);
    assert.equal(found.visibility, 'PREPARING');
    assert.equal(found.country.code, city.country.code);
    assert.deepEqual(found.coordinates, city.coordinates);
  }
  // 상세와 검색도 실제 공개 API를 확인함. 이미지는 없는 준비 중 응답임.
  for (const city of data.cities.filter((c) =>
    ['Seoul', 'Paris', 'New York', 'Cape Town', 'Sydney'].includes(c.nameEn),
  )) {
    const id = receipt.cities[city.fixtureKey].id;
    const detail = await fetch(new URL(`/api/v1/cities/${id}`, origin));
    assert.equal(detail.status, 200);
    assert.equal((await detail.json()).visibility, 'PREPARING');
    const search = await fetch(
      new URL(`/api/v1/search?q=${encodeURIComponent(city.nameKo)}`, origin),
    );
    assert.equal(search.status, 200);
    assert.ok((await search.json()).items.some((x) => x.type === 'CITY' && x.city.id === id));
  }
  const adminIds = new Set();
  let adminCursor = null,
    adminPages = 0;
  do {
    const query = new URLSearchParams({ limit: '20' });
    if (adminCursor) query.set('cursor', adminCursor);
    const { data: page } = await api.request(`/admin/cities?${query}`);
    for (const city of page.items) {
      assert.ok(!adminIds.has(city.id), '관리자 페이지 간 도시 중복');
      adminIds.add(city.id);
    }
    adminCursor = page.nextCursor;
    assert.ok(++adminPages <= 100, '관리자 커서가 끝나지 않음.');
  } while (adminCursor);
  for (const entry of Object.values(receipt.cities)) assert.ok(adminIds.has(entry.id));
  const afterTiming = await publicListTiming();
  receipt.firstImport ||= receipt.lastRun;
  receipt.lastRun = {
    ...counts,
    afterTiming,
    publicListCount: publicList.length,
    adminPages,
    adminCityCount: adminIds.size,
    dbCounts: rows(`SELECT (SELECT count(*) FROM tripee.city)::int AS cities,
      (SELECT count(*) FROM tripee.country)::int AS countries,
      (SELECT count(*) FROM tripee.city_edit_lock)::int AS locks`)[0],
  };
  receipt.firstImport ||= receipt.lastRun;
  await persist();
  console.log(
    JSON.stringify({ ...counts, publicListCount: publicList.length, timing: afterTiming }),
  );
} finally {
  try {
    if (lease && currentCityId)
      await api.request(`/admin/cities/${currentCityId}/edit-lock`, {
        method: 'DELETE',
        token: lease,
      });
  } finally {
    try {
      if (loggedIn) await api.logout();
    } finally {
      await rmdir(lockDirectory);
    }
  }
}
