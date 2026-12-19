// 기존 비공개 검수 도시에서 422 응답·DB 상태 보존·수정 후 저장을 검증함. 새 자료를 생성하지 않음.
import assert from 'node:assert/strict';
import { readFile, writeFile } from 'node:fs/promises';
import { localOrigin, acquire, client, draftWrite, expectedVersion } from './client.mjs';

const origin = localOrigin();
const cityId = process.env.TRIPEE_REVIEW_CITY_ID;
assert.match(cityId || '', /^[1-9][0-9]*$/, '검수용 비공개 도시 ID를 지정해야 함');
assert.ok(process.env.TRIPEE_REVIEW_CREDENTIALS, '검수 계정 파일을 지정해야 함');
const credentials = JSON.parse(await readFile(process.env.TRIPEE_REVIEW_CREDENTIALS, 'utf8'));
const checks = [],
  requests = [];
const api = client(origin, requests);
let token;
const path = `/admin/cities/${cityId}`;
let failure = null,
  loggedIn = false,
  summary = {},
  cleanupFailure = null;
const check = (label) => {
  checks.push(label);
  console.log(`PASS ${label}`);
};
async function invalid(endpoint, body, pointer, options = {}) {
  await assert.rejects(api.request(endpoint, { method: 'PUT', body, ...options }), (error) => {
    assert.equal(error.status, 422);
    assert.ok(
      error.violations.some((v) => v.path === pointer),
      `필드 오류 경로 누락: ${pointer}`,
    );
    for (const item of error.violations) {
      assert.equal(typeof item.path, 'string');
      assert.ok(item.code && item.message);
    }
    assert.ok(error.traceId);
    return true;
  });
}
try {
  await api.login(credentials.loginA, credentials.password);
  loggedIn = true;
  const { data: city } = await api.request(path);
  assert.equal(city.visibility, 'HIDDEN');
  assert.equal(city.nameKo, '관리자 브라우저 검수', '전용 검수 도시만 사용해야 함');
  token = await acquire(api, path);
  const { data: original, etag } = await api.request(path + '/draft', { token });
  const body = draftWrite(original);
  const writeOptions = { token, etag };
  check('기존 비공개 검수 도시·실제 세션/편집권 확인');

  await invalid(
    '/admin/source-documents',
    { url: 'javascript:invalid', title: ' ', publisher: null },
    '/url',
    { method: 'POST' },
  );
  check('출처 등록 422의 URL 오류 경로');

  await invalid(
    path + '/draft',
    { ...body, coordinates: { latitude: 91, longitude: 135 } },
    '/coordinates/latitude',
    writeOptions,
  );
  check('저장 오류의 위도 경로');
  await invalid(
    `${path}/draft`,
    { ...body, tagIds: ['9223372036854775807'] },
    '/tagIds/0',
    writeOptions,
  );
  check('DB에서 찾지 못한 태그의 필드 오류');
  await invalid(
    `${path}/draft`,
    {
      ...body,
      photos: [
        { photoAssetId: '9223372036854775807', displayOrder: 1, altText: '검수', caption: null },
      ],
    },
    '/photos/0/photoAssetId',
    writeOptions,
  );
  check('DB에서 찾지 못한 사진 연결의 필드 오류');

  const safety = await api.request(`${path}/safety`);
  await invalid(`${path}/safety`, { reviewState: 'PARTIAL', items: [] }, '/items', {
    etag: safety.etag,
  });
  assert.equal((await api.request(`${path}/safety`)).etag, safety.etag);
  check('안전 독립 게시 422의 본문 경로·실패 롤백');
  await invalid(
    `${path}/draft/safety-reviews`,
    {
      ...expectedVersion(original),
      reviewedPublicSafetyRevisionId: safety.data.revisionId,
      safety: { reviewState: 'INVALID', items: [] },
    },
    '/safety/reviewState',
    { method: 'POST', token },
  );
  check('안전 재검토 422의 safety 접두사');

  const upload = new FormData();
  upload.set('file', new Blob([new Uint8Array([1])], { type: 'image/png' }));
  upload.set(
    'metadata',
    new Blob(
      [
        JSON.stringify({
          sourceUrl: 'https://example.com/review',
          creatorName: null,
          licenseName: null,
          licenseUrl: null,
          usageNote: null,
          rightsConfirmed: true,
        }),
      ],
      { type: 'application/json' },
    ),
  );
  await invalid(`${path}/photo-assets`, upload, '/metadata/usageNote', {
    method: 'POST',
    token,
  });
  check('사진 권리 메타데이터 422의 multipart 경로');

  const unchanged = await api.request(`${path}/draft`, { token });
  assert.deepEqual(unchanged.data, original);
  assert.equal(unchanged.etag, etag);
  check('실패 요청 뒤 초안 전체·버전 불변');
  const after = await api.request(path + '/draft', { method: 'PUT', body, ...writeOptions });
  assert.notEqual(after.etag, etag);
  const saved = await api.request(path + '/draft', { token });
  assert.equal(saved.etag, after.etag);
  assert.deepEqual(draftWrite(saved.data), body);
  check('오류 수정 후 같은 업무 내용 저장·재조회 복구');
  summary = {
    cityId,
    beforeVersion: original.editVersion,
    afterVersion: saved.data.editVersion,
    businessFieldsUnchanged: true,
    newCities: 0,
    newSources: 0,
    newPhotoAssets: 0,
  };
} catch (error) {
  failure = `${error.code || error.name}: ${error.message}`;
  console.error(`FAIL ${failure}`);
  process.exitCode = 1;
} finally {
  // 선행 요청의 성공 여부와 무관하게 획득한 잠금과 세션을 정리함.
  try {
    if (token) {
      await api.request(`${path}/edit-lock`, { method: 'DELETE', token });
    }
  } catch {
    cleanupFailure = '편집권 해제 실패';
  }
  if (loggedIn) {
    try {
      await api.logout();
    } catch {
      cleanupFailure ||= '로그아웃 실패';
    }
  }
  if (cleanupFailure) {
    failure ||= cleanupFailure;
    process.exitCode = 1;
  }
  await writeFile(
    new URL('../../.local-archive/admin-validation-review-result.json', import.meta.url),
    JSON.stringify(
      { origin: origin.origin, checks, failure, cleanupFailure, summary, requests },
      null,
      2,
    ),
  );
  console.log(JSON.stringify({ checks: checks.length, failure, cleanupFailure, summary }));
}
