// 로컬 검수 DB에 검수용 도시·출처를 생성함. 운영 서버에서는 실행하지 않음.
import assert from 'node:assert/strict';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import {
  localOrigin,
  acquire,
  client,
  draftWrite,
  expectedVersion,
  safetyWrite,
} from './client.mjs';

const origin = localOrigin();
const credentialPath = process.env.TRIPEE_REVIEW_CREDENTIALS;
assert.ok(credentialPath, 'TRIPEE_REVIEW_CREDENTIALS에 로컬 검수 계정 파일을 지정해야 함');
const credentials = JSON.parse(await readFile(credentialPath, 'utf8'));
const requests = [],
  checks = [];
const a = client(origin, requests),
  b = client(origin, requests);
async function createCity(countryId) {
  const { data } = await a.request('/admin/cities', {
    method: 'POST',
    body: { countryId, nameKo: null, nameEn: null, coordinates: null, tagline: null },
  });
  return data.city.id;
}
async function edit(id) {
  const base = path(id);
  const city = await a.request(base);
  const token = await acquire(a, base);
  const request = (suffix, options = {}) => a.request(base + suffix, { token, ...options });
  let draft = await request('/draft', { method: city.data.draftRevisionId ? 'GET' : 'POST' });
  const post = (suffix, body = expectedVersion(draft.data)) =>
    request('/draft/' + suffix, { method: 'POST', body });
  const updateCity = async (method, body) =>
    request('', { method, body, etag: (await a.request(base)).etag });
  return {
    token,
    get draft() {
      return draft.data;
    },
    get etag() {
      return draft.etag;
    },
    async save(value) {
      draft = await request('/draft', { method: 'PUT', etag: draft.etag, body: draftWrite(value) });
    },
    async preview() {
      return (await post('preview')).data;
    },
    publish: () => post('publications'),
    async review(safety) {
      await post('safety-reviews', {
        ...expectedVersion(draft.data),
        reviewedPublicSafetyRevisionId: safety.revisionId,
        safety: safetyWrite(safety),
      });
      draft = await request('/draft');
    },
    async upload(file, metadata) {
      const body = new FormData();
      body.set('file', file, 'review.png');
      body.set('metadata', new Blob([JSON.stringify(metadata)], { type: 'application/json' }));
      return (await request('/photo-assets', { method: 'POST', body })).data;
    },
    visibility: (visibility) => updateCity('PATCH', { visibility }),
    discard: () => request('/draft', { method: 'DELETE', etag: draft.etag }),
    remove: () => updateCity('DELETE'),
    close: () => request('/edit-lock', { method: 'DELETE' }),
  };
}
const check = (message) => {
  checks.push(message);
  console.log(`PASS ${message}`);
};
const prefix = `관리자 검수 ${Date.now()}`;
const path = (id) => `/admin/cities/${id}`;
try {
  await assert.rejects(a.current(), { status: 401 });
  check('미인증 관리자 API 차단');
  await a.login(credentials.loginA, credentials.password);
  await b.login(credentials.loginB, credentials.password);
  check('실제 계정 로그인·CSRF 재발급·세션 조회');
  const country = (await a.request('/admin/countries')).data.items.find((x) => x.code === 'JP');
  const tag = (await a.request('/admin/tags')).data.items.find((x) => x.isActive);
  const id = await createCity(country.id);
  let editor = await edit(id);
  const initialEtag = editor.etag;
  await assert.rejects(
    b.request(`${path(id)}/edit-lock`, {
      method: 'POST',
      body: { editorInstanceId: crypto.randomUUID() },
    }),
    { status: 409, code: 'EDIT_LOCK_HELD' },
  );
  check('두 관리자 편집권 경합 차단');
  await a.request('/admin/source-documents', {
    method: 'POST',
    body: {
      title: `${prefix} 자체 검수 자료`,
      url: `https://example.com/admin-review/${Date.now()}`,
      publisher: '로컬 검수',
      publisherType: 'GOVERNMENT',
      channel: 'WEBSITE',
    },
  });
  const sourceId = (await a.request('/admin/source-documents?q=' + encodeURIComponent(prefix))).data
    .items[0].id;
  const source = () => [
    {
      sourceDocumentId: sourceId,
      evidenceNote: '기능 검수용 자체 작성 자료이며 실제 여행 정보가 아님.',
      reviewAction: 'CONFIRM',
    },
  ];
  // 자체 생성 1×1 PNG fixture. 브라우저에 표시할 여행 콘텐츠가 아님.
  const bytes = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=',
    'base64',
  );
  const asset = await editor.upload(new Blob([bytes], { type: 'image/png' }), {
    sourceKind: 'SELF',
    sourceUrl: null,
    creatorName: '로컬 검수',
    licenseName: null,
    licenseUrl: null,
    usageNote: '검수용 1픽셀 이미지',
    rightsConfirmed: true,
  });
  assert.ok(asset.id);
  await editor.save({
    ...editor.draft,
    nameKo: prefix,
    nameEn: 'Admin review fixture',
    coordinates: { latitude: 35, longitude: 135 },
    tagline: '관리자 실제 연동 검수 자료',
    tagIds: [tag.id],
    photos: [
      { asset, displayOrder: 1, altText: '검수용 1픽셀 이미지', caption: '실제 여행 사진 아님' },
    ],
    contentItems: ['EXPERIENCE', 'VISIT_PERIOD', 'ARRIVAL', 'LOCAL_TRANSPORT'].map((kind) => ({
      id: null,
      kind,
      title: `${kind} 검수`,
      body: '로컬 관리자 연동 검수용 본문',
      isSelected: true,
      displayOrder: 1,
      sources: source(),
    })),
  });
  assert.equal(editor.draft.nameKo, prefix);
  assert.ok(
    editor.draft.contentItems.every((x) => x.sources.every((s) => s.checkedAt && s.checkedBy)),
  );
  await assert.rejects(
    a.request(`${path(id)}/draft`, {
      method: 'PUT',
      etag: initialEtag,
      token: editor.token,
      body: {},
    }),
    { status: 412 },
  );
  check('사진 multipart 업로드·전체 초안 저장·확인자/확인일·오래된 ETag 차단');
  const first = editor.draft.contentItems[0];
  await editor.save({
    ...editor.draft,
    contentItems: editor.draft.contentItems.map((item) =>
      item.id === first.id
        ? {
            ...item,
            body: '변경 후 재검토할 본문',
            sources: item.sources.map((s) => ({ ...s, reviewAction: 'KEEP' })),
          }
        : item,
    ),
  });
  assert.equal(editor.draft.contentItems[0].sources[0].checkedAt, null);
  let preview = await editor.preview();
  assert.equal(preview.canPublish, false);
  check('내용 변경 시 기존 근거 확인 무효화·게시 차단');
  await editor.save({
    ...editor.draft,
    contentItems: editor.draft.contentItems.map((item) => ({
      ...item,
      sources: item.sources.map((s) => ({ ...s, reviewAction: 'CONFIRM' })),
    })),
  });
  preview = await editor.preview();
  assert.equal(preview.canPublish, true);
  await editor.publish();
  let response = await fetch(new URL(`/api/v1/cities/${id}`, origin));
  assert.equal(response.status, 200);
  let publicCity = await response.json();
  assert.equal(publicCity.nameKo, prefix);
  assert.ok(publicCity.photos.length);
  const list = await (await fetch(new URL('/api/v1/cities', origin))).json();
  assert.ok(list.items.some((x) => x.id === id));
  const search = await (
    await fetch(new URL(`/api/v1/search?q=${encodeURIComponent(prefix)}`, origin))
  ).json();
  assert.ok(search.items.some((x) => x.type === 'CITY' && x.city.id === id));
  response = await fetch(new URL(publicCity.photos[0].imageUrl, origin));
  assert.equal(response.status, 200);
  await response.arrayBuffer();
  check('게시 미리보기·도시 게시·공개 상세·공개 사진 조회');
  editor = await edit(id);
  await editor.save({ ...editor.draft, safetyDraft: { reviewState: 'UNVERIFIED', items: [] } });
  const safety = await b.request(path(id) + '/safety');
  const items = [1, 2].map((displayOrder) => ({
    kind: displayOrder === 1 ? 'OFFICIAL_ADVISORY' : 'LOCAL_CAUTION',
    assessment: displayOrder === 1 ? 'NOT_ISSUED' : 'CAUTION',
    officialLevel: null,
    scopeType: 'CITY',
    originalScopeText: '검수 도시 전체',
    cityCoverage: 'WHOLE_CITY',
    cityScopeNote: '검수 범위 설명',
    title: `복수 안전정보 ${displayOrder}`,
    body: '실제 여행 안내가 아닌 검수 문구',
    displayOrder,
    effectiveFrom: null,
    effectiveUntil: null,
    sources: source(),
  }));
  const checked = await b.request(path(id) + '/safety', {
    method: 'PUT',
    etag: safety.etag,
    body: { reviewState: 'CHECKED', items },
  });
  assert.equal(checked.data.items.length, 2);
  preview = await editor.preview();
  assert.equal(preview.canPublish, false);
  assert.ok(preview.violations.some((v) => v.code === 'SAFETY_CHANGED'));
  await assert.rejects(
    a.request(`${path(id)}/draft/publications`, {
      method: 'POST',
      token: editor.token,
      body: expectedVersion(editor.draft),
    }),
    { code: 'SAFETY_CHANGED' },
  );
  check('일반 편집권 없는 복수 안전정보 독립 게시·오래된 기반의 일반 게시 차단');
  const { data: latest } = await a.request(path(id) + '/safety');
  await editor.review({
    ...latest,
    items: latest.items.map((item) => ({
      ...item,
      sources: item.sources.map((source) => ({ ...source, reviewAction: 'CONFIRM' })),
    })),
  });
  await editor.save({ ...editor.draft, tagline: '재검토 후 저장한 일반 입력' });
  assert.equal(editor.draft.tagline, '재검토 후 저장한 일반 입력');
  preview = await editor.preview();
  assert.equal(preview.canPublish, true);
  await editor.publish();
  check('최신 안전정보 재검토·재저장·재게시');
  editor = await edit(id);
  await editor.visibility('HIDDEN');
  response = await fetch(new URL(`/api/v1/cities/${id}`, origin));
  assert.equal(response.status, 404);
  const hiddenList = await (await fetch(new URL('/api/v1/cities', origin))).json();
  assert.ok(!hiddenList.items.some((x) => x.id === id));
  const hiddenSearch = await (
    await fetch(new URL(`/api/v1/search?q=${encodeURIComponent(prefix)}`, origin))
  ).json();
  assert.ok(!hiddenSearch.items.some((x) => x.type === 'CITY' && x.city.id === id));
  await editor.visibility('PREPARING');
  response = await fetch(new URL(`/api/v1/cities/${id}`, origin));
  assert.equal((await response.json()).visibility, 'PREPARING');
  await editor.visibility('HIDDEN');
  await editor.discard();
  await editor.close();
  check('비공개·준비 중 전환의 공개 응답 반영·초안 폐기');
  editor = await edit(id);
  await editor.remove();
  response = await fetch(new URL(`/api/v1/cities/${id}`, origin));
  assert.equal(response.status, 404);
  const events = (await a.request('/admin/audit-events?cityRefId=' + id)).data.items;
  const deletion = events.find((x) => x.action === 'DELETE');
  assert.ok(deletion);
  const event = (await a.request('/admin/audit-events/' + deletion.id)).data;
  assert.ok(event.beforeData || event.afterData);
  check('도시 삭제 후 공개 조회 차단·감사 이력 보존');
  const browserCityId = await createCity(country.id);
  editor = await edit(browserCityId);
  await editor.save({
    ...editor.draft,
    nameKo: '관리자 브라우저 검수',
    nameEn: 'Admin browser review',
    coordinates: { latitude: 35, longitude: 135 },
    tagline: '실제 서버 브라우저 검수 전용',
  });
  await editor.close();
  await a.logout();
  await assert.rejects(a.current(), { status: 401 });
  await b.logout();
  check('편집 종료·로그아웃 후 인증 차단');
  await mkdir('.local-archive', { recursive: true });
  await writeFile(
    '.local-archive/admin-live-review-result.json',
    JSON.stringify(
      {
        date: new Date().toISOString(),
        origin: origin.origin,
        checks,
        requests,
        browserCityId,
        deletedCityId: id,
      },
      null,
      2,
    ),
  );
  console.log(`실제 검수 ${checks.length}개 흐름 통과. 브라우저 검수 도시 ID: ${browserCityId}`);
} catch (error) {
  console.error(`FAIL ${error.stack}`);
  process.exitCode = 1;
}
