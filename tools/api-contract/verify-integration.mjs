import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';

const spec = JSON.parse(
  await readFile(new URL('../../docs/backend/openapi-v1.json', import.meta.url)),
);
const file = new URL('../../backend/build/contract/responses.jsonl', import.meta.url);
const raw = await readFile(file, 'utf8');
const responses = raw.trim().split('\n').filter(Boolean).map(JSON.parse);
assert.ok(
  responses.length >= 50,
  '통합 응답이 충분하지 않습니다. postgresContainerTest를 실행하세요.',
);
const ajv = new Ajv2020({ strict: false, allErrors: true });
addFormats(ajv);
ajv.addSchema({ ...spec, $id: 'urn:tripee:integration' });
const seen = new Set();
const missingItems = new Set([
  '도시 중복 후보',
  '게시명과 다른 초안명',
  '도시 안전 점검',
  '국가 안전 점검',
  '삭제 도시명',
  '첫 초안 폐기 차단',
]);
const missingCityConflicts = new Set([
  'CITY_DUPLICATE',
  'CITY_COORDINATES_REQUIRED',
  'CITY_CONFIRM_REQUIRED',
]);
const missingSafetyConflicts = new Set([
  'put /admin/cities/{cityId}/draft',
  'post /admin/cities/{cityId}/draft/publications',
  'post /admin/cities/{cityId}/draft/safety-reviews',
]);
const failures = [];
const escape = (value) => value.replaceAll('~', '~0').replaceAll('/', '~1');
function resolvePath(path) {
  // /admin/cities/duplicates 같은 고정 경로가 /admin/cities/{cityId}보다 우선함.
  if (Object.hasOwn(spec.paths, path)) return path;
  const actual = path.split('/');
  return Object.keys(spec.paths).find((candidate) => {
    const parts = candidate.split('/');
    return (
      parts.length === actual.length &&
      parts.every((p, i) => /^\{[^}]+\}$/.test(p) || p === actual[i])
    );
  });
}
for (const response of responses) {
  const path = resolvePath(response.path);
  const label = `${response.method.toUpperCase()} ${response.path} ${response.status}`;
  try {
    assert.ok(path, '명세에 없는 경로');
    const operation = spec.paths[path][response.method];
    assert.ok(operation, '명세에 없는 메서드');
    const contract = operation.responses[response.status];
    assert.ok(contract, '명세에 없는 상태 코드');
    if (!contract.headers?.['Cache-Control']) {
      assert.equal(response.headers['cache-control'], 'no-store', 'Cache-Control');
    }
    for (const [header, definition] of Object.entries(contract.headers ?? {})) {
      const value = response.headers[header.toLowerCase()];
      assert.ok(value, `${header} 누락`);
      const validateHeader = ajv.compile(definition.schema);
      assert.ok(validateHeader(value), `${header}: ${ajv.errorsText(validateHeader.errors)}`);
    }
    const mime = response.contentType?.split(';')[0];
    if (contract.content) {
      assert.ok(contract.content[mime], `명세에 없는 Content-Type: ${mime}`);
      if (mime.includes('json')) {
        const pointer = `#/paths/${escape(path)}/${response.method}/responses/${response.status}/content/${escape(mime)}/schema`;
        const validate = ajv.compile({ $ref: `urn:tripee:integration${pointer}` });
        assert.ok(validate(response.body), ajv.errorsText(validate.errors, { separator: '; ' }));
      }
    } else assert.equal(response.body, undefined, '본문이 없는 응답에 JSON이 포함됨');
    if (response.status === 409 && response.body?.code === 'SAFETY_CHANGED') {
      missingSafetyConflicts.delete(`${response.method} ${path}`);
    }
    if (response.method === 'post' && path === '/admin/cities' && response.status === 409) {
      missingCityConflicts.delete(response.body.code);
    }
    if (
      response.method === 'delete' &&
      path === '/admin/cities/{cityId}/draft' &&
      response.status === 409 &&
      response.body.code === 'INITIAL_DRAFT_REQUIRED'
    )
      missingItems.delete('첫 초안 폐기 차단');
    if (path === '/admin/audit-events' && response.status === 200) {
      const items = response.body.items;
      if (items.some((event) => event.action === 'DELETE' && event.cityName)) {
        missingItems.delete('삭제 도시명');
      }
      for (let i = 1; i < items.length; i++) {
        assert.ok(BigInt(items[i - 1].id) > BigInt(items[i].id), '이력 ID 내림차순');
      }
    }
    if (path === '/admin/cities' && response.method === 'get' && response.status === 200) {
      const items = response.body.items;
      assert.equal(new Set(items.map((item) => item.id)).size, items.length, '도시 목록 ID 중복');
      if (
        items.some(
          (item) =>
            item.publishedRevisionId &&
            item.draftRevisionId &&
            item.draftNameKo &&
            item.draftNameKo !== item.nameKo &&
            item.draftNameEn &&
            item.draftNameEn !== item.nameEn,
        )
      )
        missingItems.delete('게시명과 다른 초안명');
    }
    if (path === '/admin/cities/duplicates' && response.status === 200) {
      const ids = response.body.items.map((candidate) => candidate.id);
      assert.equal(new Set(ids).size, ids.length, '도시별 중복 후보는 한 건만 반환해야 함');
      if (ids.length) missingItems.delete('도시 중복 후보');
    }
    if (path === '/admin/safety-source-checks' && response.status === 200) {
      for (const item of response.body.items) {
        missingItems.delete(item.cityId === null ? '국가 안전 점검' : '도시 안전 점검');
      }
    }
    seen.add(`${response.method} ${path} ${response.status}`);
  } catch (error) {
    failures.push(`${label}: ${error.message}`);
  }
}
for (const route of missingSafetyConflicts) failures.push(`SAFETY_CHANGED 검증 누락: ${route}`);
for (const code of missingCityConflicts) failures.push(`도시 생성 충돌 검증 누락: ${code}`);
for (const item of missingItems) failures.push(`응답 항목 검증 누락: ${item}`);
for (const required of [
  'get /cities 200',
  'get /tags 200',
  'get /search 200',
  'get /cities 400',
  'get /admin/session 401',
  'get /admin/countries/JP/safety 401',
  'put /admin/countries/JP/safety 200',
  'put /admin/countries/JP/safety 412',
  'put /admin/countries/JP/safety 422',
  'get /admin/countries/JP/safety/revisions/{revisionId} 200',
  'post /admin/cities 201',
  'post /admin/cities 415',
  'post /admin/cities/{cityId}/photo-assets 400',
  'post /admin/cities/{cityId}/photo-assets 201',
  'get /admin/cities/{cityId}/photo-assets/rights 200',
  'post /admin/cities/{cityId}/photo-assets/{photoId}/correct 200',
  'post /admin/cities/{cityId}/photo-assets/{photoId}/block 200',
  'post /admin/cities/{cityId}/photo-assets/{photoId}/review 200',
  'post /admin/cities/{cityId}/photo-assets/{photoId}/release 409',
  'post /admin/cities/{cityId}/photo-assets/{photoId}/release 412',
  'post /admin/cities/{cityId}/photo-assets/{photoId}/release 200',
  'get /admin/cities/{cityId}/photo-assets/{photoId}/original 200',
  'get /admin/cities/{cityId}/photo-assets/{photoId}/original 401',
  'get /admin/cities/{cityId}/photo-assets/{photoId}/original 404',
  'get /admin/cities/{cityId}/photo-assets/{photoId}/evidence 200',
  'put /admin/cities/{cityId}/photo-assets/{photoId}/evidence/hold 200',
  'get /admin/cities/{cityId}/photo-assets/{photoId}/evidence/{evidenceId}/file 200',
  'get /admin/cities/{cityId}/photo-assets/{photoId}/evidence/{evidenceId}/file 401',
  'get /media/photo-assets/{assetId} 200',
  'get /media/photo-assets/{assetId} 404',
  'get /media/photo-assets/{assetId}/large 200',
  'get /media/photo-assets/{assetId}/large 404',
  'put /admin/cities/{cityId}/draft 200',
  'put /admin/cities/{cityId}/draft 412',
  'post /admin/cities/{cityId}/draft/publications 422',
  'post /admin/cities/{cityId}/draft/publications 201',
  'get /admin/cities/{cityId}/revisions/{revisionId} 200',
  'get /admin/audit-events 200',
  'get /admin/audit-events/{eventId} 200',
  'delete /admin/cities/{cityId}/draft 204',
  'delete /admin/cities/{cityId} 204',
])
  if (!seen.has(required)) failures.push(`필수 검증 누락: ${required}`);
if (failures.length) {
  for (const failure of failures) console.error(failure);
  process.exitCode = 1;
} else
  console.log(`실제 응답 ${responses.length}건, 경로·메서드·상태 ${seen.size}종 계약 검증 통과`);
