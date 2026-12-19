// 로컬 검수 DB의 합성 자료로 페이지 이동·커서 재사용·검색 결과를 검사함.
import assert from 'node:assert/strict';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { localOrigin, client } from './client.mjs';

const origin = localOrigin();
const credentialPath = process.env.TRIPEE_REVIEW_CREDENTIALS;
assert.ok(credentialPath, 'TRIPEE_REVIEW_CREDENTIALS에 로컬 검수 계정 파일을 지정해야 함');
const credentials = JSON.parse(await readFile(credentialPath, 'utf8'));
const requests = [],
  checks = [];
const api = client(origin, requests);
const sourcePrefix = '관리자 페이지 검수 출처';
const cityPrefix = '관리자 페이지 검수 도시';
const check = (label) => {
  checks.push(label);
  console.log(`PASS ${label}`);
};
async function allPages(path, q) {
  const items = [];
  let cursor;
  do {
    const query = new URLSearchParams({ q, limit: '100' });
    if (cursor) query.set('cursor', cursor);
    const { data } = await api.request(`${path}?${query}`);
    items.push(...data.items);
    cursor = data.nextCursor;
  } while (cursor);
  return items;
}
let failure;
try {
  await api.login(credentials.loginA, credentials.password);
  const countryId = (await api.request('/admin/countries')).data.items.find(
    (x) => x.code === 'JP',
  ).id;
  // 고정 접두사의 검수 자료만 보충하여 재실행 시 자료가 계속 증가하지 않게 함.
  const sources = await allPages('/admin/source-documents', sourcePrefix);
  for (let n = sources.length; n < 101; n++) {
    await api.request('/admin/source-documents', {
      method: 'POST',
      body: {
        title: `${sourcePrefix} ${String(n + 1).padStart(3, '0')}`,
        url: `https://example.com/admin-pagination/source-${n + 1}`,
        publisher: '로컬 합성 검수 자료',
      },
    });
  }
  const cities = await allPages('/admin/cities', cityPrefix);
  for (let n = cities.length; n < 3; n++) {
    const { data } = await api.request('/admin/cities', {
      method: 'POST',
      body: {
        countryId,
        nameKo: `${cityPrefix} ${n + 1}`,
        nameEn: 'Pagination review fixture',
        coordinates: { latitude: 35, longitude: 135 },
        tagline: '공개하지 않는 페이지 검수 자료',
      },
    });
    cities.push(data.city);
  }

  const query = new URLSearchParams({ q: sourcePrefix, limit: '100' });
  const page = async () => (await api.request('/admin/source-documents?' + query)).data;
  const first = await page();
  assert.equal(first.items.length, 100);
  assert.ok(first.nextCursor);
  query.set('cursor', first.nextCursor);
  const second = await page();
  assert.equal(second.items.length, 1);
  assert.equal(second.nextCursor, null);
  assert.deepEqual(await page(), second);
  assert.equal(new Set([...first.items, ...second.items].map((x) => x.id)).size, 101);
  check('출처 100+1건 페이지 이동·동일 커서 재조회·중복 없음');
  query.set('q', cityPrefix);
  await assert.rejects(page(), { status: 400 });
  query.delete('cursor');
  assert.deepEqual((await page()).items, []);
  check('검색 조건 변경 시 이전 커서 거부·빈 결과 확인');
  const cityQuery = new URLSearchParams({ q: cityPrefix, limit: '2' });
  const cityPage = async () => (await api.request('/admin/cities?' + cityQuery)).data;
  const start = await cityPage();
  assert.equal(start.items.length, 2);
  assert.ok(start.nextCursor);
  cityQuery.set('cursor', start.nextCursor);
  const end = await cityPage();
  assert.equal(end.nextCursor, null);
  assert.deepEqual(
    [...start.items, ...end.items].map((x) => x.id).sort(),
    cities.map((x) => x.id).sort(),
  );
  check('도시 2+1건 페이지 이동·누락 없음');
  const audit = (await api.request('/admin/audit-events?cityRefId=' + cities[0].id)).data;
  assert.ok(audit.items.length);
  assert.equal(
    (await api.request('/admin/audit-events/' + audit.items[0].id)).data.id,
    audit.items[0].id,
  );
  check('감사 이력 목록·상세 일치');
} catch (error) {
  failure = error.message;
  throw error;
} finally {
  await api.logout();
  await mkdir('.local-archive', { recursive: true });
  await writeFile(
    '.local-archive/admin-pagination-review-result.json',
    JSON.stringify({ checks, requests, failure }, null, 2),
  );
}
