import test from 'node:test';
import assert from 'node:assert/strict';
import { createAdminApi, AdminApiError } from './adminApi.js';

const json = (body, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
function mock(responses) {
  const calls = [];
  const api = createAdminApi(async (url, options) => {
    calls.push({ url, ...options });
    const response = responses.shift();
    if (response instanceof Error) throw response;
    assert.ok(response, `예상하지 않은 요청: ${url}`);
    return response;
  });
  return { api, calls };
}

test('로그인 전 CSRF를 발급하고 로그인 이후 토큰을 교체해 활동·로그아웃에 사용함', async () => {
  const { api, calls } = mock([
    json({ headerName: 'X-CSRF-TOKEN', token: 'before-login' }),
    json({ admin: { id: '1' } }),
    json({ headerName: 'X-CSRF-TOKEN', token: 'after-login' }),
    json({ admin: { id: '1' } }),
    new Response(null, { status: 204 }),
  ]);
  await api.login('admin-test', 'test-only');
  await api.activity('CLICK');
  await api.logout();
  assert.equal(calls.length, 5);
  assert.equal(calls[1].headers['X-CSRF-TOKEN'], 'before-login');
  assert.deepEqual(JSON.parse(calls[1].body), { loginId: 'admin-test', password: 'test-only' });
  assert.equal(calls[3].headers['X-CSRF-TOKEN'], 'after-login');
  assert.equal(calls[4].headers['X-CSRF-TOKEN'], 'after-login');
  assert.equal(calls[4].method, 'DELETE');
  for (const call of calls) {
    assert.equal(call.credentials, 'same-origin');
    assert.equal(call.cache, 'no-store');
  }
});

test('세션 복원과 도시 조회는 CSRF 발급 없이 읽기 요청만 보냄', async () => {
  const { api, calls } = mock([
    json({ admin: { id: '1' } }),
    json({ items: [], nextCursor: null }),
    json({ id: '1' }),
  ]);
  await api.session();
  await api.cities({ q: ' 교토 & 일본 ', visibility: 'PUBLIC', cursor: 'opaque+/=' });
  await api.city('1');
  const query = new URL(calls[1].url, 'http://localhost').searchParams;
  assert.equal(query.get('q'), '교토 & 일본');
  assert.equal(query.get('visibility'), 'PUBLIC');
  assert.equal(query.get('cursor'), 'opaque+/=');
  assert.equal(query.get('limit'), '20');
  assert.deepEqual(
    calls.map((call) => call.method),
    ['GET', 'GET', 'GET'],
  );
});

test('전체 상태·빈 검색어·첫 페이지는 선택 필터와 커서를 보내지 않음', async () => {
  const { api, calls } = mock([json({ items: [], nextCursor: null })]);
  await api.cities({ q: '  ', visibility: '' });
  assert.equal(calls[0].url, '/api/v1/admin/cities?limit=20');
});

const country = { id: '9007199254740993', code: 'JP', nameKo: '일본', nameEn: 'Japan' };
const cityInput = {
  countryId: country.id,
  nameKo: '교토',
  nameEn: null,
  coordinates: { latitude: 35, longitude: 135 },
  tagline: null,
};
const created = {
  city: {
    id: '9223372036854775807',
    country,
    visibility: 'HIDDEN',
    nameKo: '교토',
    nameEn: null,
    publishedRevisionId: null,
    draftRevisionId: '9007199254740995',
    draftEditVersion: '0',
    publishedSafetyRevisionId: null,
  },
  draftRevisionId: '9007199254740995',
};
const csrf = () => json({ headerName: 'X-CSRF-TOKEN', token: 'token' });
const invalidResponse = { status: 502, code: 'INVALID_RESPONSE' };

test('국가 목록은 CSRF 없이 조회하고 빈 목록과 큰 문자열 ID를 보존함', async () => {
  const { api, calls } = mock([json({ items: [] }), json({ items: [country] })]);
  const { signal } = new AbortController();
  assert.deepEqual(await api.countries(signal), { items: [] });
  assert.deepEqual(await api.countries(signal), { items: [country] });
  assert.equal(calls.length, 2);
  for (const call of calls) {
    assert.equal(call.url, '/api/v1/admin/countries');
    assert.equal(call.method, 'GET');
    assert.equal(call.signal, signal);
    assert.equal(call.headers['X-CSRF-TOKEN'], undefined);
  }
});

test('도시 생성은 CSRF와 입력을 한 번 전송하고 도시와 최초 초안 ID를 반환함', async () => {
  const { api, calls } = mock([csrf(), json(created, 201)]);
  const { signal } = new AbortController();
  assert.deepEqual(await api.createCity(cityInput, signal), created);
  assert.deepEqual(
    calls.map(({ method, url }) => [method, url]),
    [
      ['GET', '/api/v1/admin/csrf'],
      ['POST', '/api/v1/admin/cities'],
    ],
  );
  assert.equal(calls[0].signal, signal);
  assert.equal(calls[1].signal, signal);
  assert.equal(calls[1].headers['X-CSRF-TOKEN'], 'token');
  assert.equal(calls[1].headers['Content-Type'], 'application/json');
  assert.equal(calls[1].headers['X-Edit-Lock-Token'], undefined);
  assert.equal(calls[1].headers['If-Match'], undefined);
  assert.deepEqual(JSON.parse(calls[1].body), cityInput);
});

test('국가 목록의 배열과 모든 항목의 ID를 확인하고 잘못된 성공 응답은 거부함', async () => {
  for (const body of [
    null,
    {},
    { items: {} },
    { items: [null] },
    { items: [country, { ...country, id: 1 }] },
  ]) {
    const { api } = mock([json(body)]);
    await assert.rejects(api.countries(), invalidResponse);
  }
});

test('생성 응답의 도시·초안 ID가 없거나 형식·소속이 맞지 않으면 재전송 없이 거부함', async () => {
  const invalid = [
    null,
    {},
    { ...created, city: null },
    { ...created, city: { ...created.city, country: { ...country, id: '2' } } },
    { ...created, city: { ...created.city, draftRevisionId: '3' } },
  ];
  for (const id of [undefined, null, 1, '', '0', '01', '-1', '1.5', '9223372036854775808']) {
    invalid.push({ ...created, city: { ...created.city, id } });
    invalid.push({ city: { ...created.city, draftRevisionId: id }, draftRevisionId: id });
  }
  for (const response of [
    new Response(null, { status: 204 }),
    ...invalid.map((body) => json(body, 201)),
  ]) {
    const { api, calls } = mock([csrf(), response]);
    await assert.rejects(api.createCity(cityInput), invalidResponse);
    assert.equal(calls.length, 2);
  }
});

test('도시 생성 중 CSRF 거절·검증 오류·응답 유실·취소가 발생해도 자동 재시도하지 않음', async () => {
  for (const [response, error] of [
    [json({ code: 'CSRF_INVALID' }, 403), { status: 403, code: 'CSRF_INVALID' }],
    [json({ code: 'VALIDATION_FAILED' }, 422), { status: 422, code: 'VALIDATION_FAILED' }],
    [new TypeError('connection lost'), { status: 503, code: 'NETWORK_ERROR' }],
    [new DOMException('Aborted', 'AbortError'), { name: 'AbortError' }],
  ]) {
    const { api, calls } = mock([csrf(), response]);
    await assert.rejects(api.createCity(cityInput), error);
    assert.equal(calls.length, 2);
  }
  const controller = new AbortController();
  const { api, calls } = mock([csrf()]);
  const pending = api.createCity(cityInput, controller.signal);
  controller.abort();
  await assert.rejects(pending, { name: 'AbortError' });
  assert.equal(calls.length, 1);
});

test('CSRF 오류는 변경 요청을 자동 재전송하지 않고 다음 수동 요청 때 갱신함', async () => {
  const { api, calls } = mock([
    json({ headerName: 'X-CSRF-TOKEN', token: 'old' }),
    json({ code: 'CSRF_INVALID' }, 403),
    json({ headerName: 'X-CSRF-TOKEN', token: 'new' }),
    new Response(null, { status: 204 }),
  ]);
  await assert.rejects(
    api.logout(),
    (error) => error.status === 403 && error.code === 'CSRF_INVALID',
  );
  assert.equal(calls.length, 2);
  await api.logout();
  assert.equal(calls[3].headers['X-CSRF-TOKEN'], 'new');
});

test('세션 만료를 구분하고 후속 로그인을 위한 토큰을 새로 받음', async () => {
  const { api, calls } = mock([
    json({ headerName: 'X-CSRF-TOKEN', token: 'old' }),
    json({ code: 'SESSION_EXPIRED' }, 401),
    json({ headerName: 'X-CSRF-TOKEN', token: 'new' }),
    json({ admin: { id: '1' } }),
  ]);
  await assert.rejects(
    api.activity('INPUT'),
    (error) => error.status === 401 && error.code === 'SESSION_EXPIRED',
  );
  await api.login('admin-test', 'test-only');
  assert.equal(calls[3].headers['X-CSRF-TOKEN'], 'new');
});

test('로그인 실패·누락 도시·비정상 응답·연결 실패를 안전한 안내로 변환함', async () => {
  const { api } = mock([
    json({ headerName: 'X-CSRF-TOKEN', token: 'token' }),
    json({ code: 'INVALID_CREDENTIALS', detail: 'private detail' }, 401),
    json({}, 404),
    new Response('<html>vite</html>', { headers: { 'Content-Type': 'text/html' } }),
    new Response('{', { headers: { 'Content-Type': 'application/json' } }),
    new TypeError('connection refused'),
  ]);
  await assert.rejects(
    api.login('bad', 'test-only'),
    (error) => error.message === '아이디 또는 비밀번호를 확인해주세요.',
  );
  await assert.rejects(api.city('missing'), (error) => error.status === 404);
  await assert.rejects(api.session(), (error) => error.code === 'INVALID_RESPONSE');
  await assert.rejects(api.session(), (error) => error.code === 'INVALID_RESPONSE');
  await assert.rejects(
    api.session(),
    (error) => error instanceof AdminApiError && error.status === 503,
  );
});

test('화면 이동으로 취소된 요청을 통신 오류로 바꾸지 않음', async () => {
  const controller = new AbortController();
  controller.abort();
  const { api, calls } = mock([new DOMException('Aborted', 'AbortError')]);
  await assert.rejects(api.cities({ signal: controller.signal }), { name: 'AbortError' });
  assert.equal(calls[0].signal, controller.signal);
});

test('초안 조회의 ETag를 유지하고 저장 요청에 CSRF·편집 토큰·버전을 전달함', async () => {
  const reply = json({ revisionId: '2' });
  reply.headers.set('ETag', '"draft-2-1"');
  const saved = json({ revisionId: '2' });
  saved.headers.set('ETag', '"draft-2-2"');
  const { api, calls } = mock([reply, json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' }), saved]);
  const draft = await api.draft('1', 'lease');
  assert.equal(draft.etag, '"draft-2-1"');
  const result = await api.saveDraft('1', 'lease', draft.etag, { nameKo: '교토' });
  assert.equal(result.etag, '"draft-2-2"');
  assert.equal(calls[2].headers['If-Match'], '"draft-2-1"');
  assert.equal(calls[2].headers['X-Edit-Lock-Token'], 'lease');
  assert.equal(calls[2].headers['X-CSRF-TOKEN'], 'csrf');
  assert.equal(calls[2].method, 'PUT');
});

test('초안 버전 헤더가 없으면 편집 가능한 응답으로 취급하지 않음', async () => {
  const { api } = mock([json({ revisionId: '2' })]);
  await assert.rejects(api.draft('1', 'lease'), (error) => error.code === 'INVALID_RESPONSE');
});

test('사진 업로드는 파일과 JSON 메타데이터를 편집권·CSRF와 함께 multipart로 전송함', async () => {
  const cityId = '9007199254740993';
  const asset = { id: '7', cityId, imageUrl: '/api/v1/media/photo-assets/7' };
  const { api, calls } = mock([
    json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' }),
    json(asset, 201),
  ]);
  const file = new File(['photo bytes'], '교토.png', { type: 'image/png' });
  const metadata = {
    sourceUrl: ' https://example.org/photo ',
    creatorName: '  ',
    sourceKind: 'CC0',
    workTitle: '   ',
    licenseName: ' CC0 1.0 ',
    licenseUrl: 'https://creativecommons.org/publicdomain/zero/1.0/',
    usageNote: ' 웹용 축소 ',
    rightsConfirmed: true,
    altText: '초안 저장 전용',
  };
  const { signal } = new AbortController();
  assert.deepEqual(await api.uploadPhoto(cityId, 'lease', file, metadata, signal), asset);
  assert.equal(calls.length, 2);
  const upload = calls[1];
  assert.equal(upload.url, `/api/v1/admin/cities/${cityId}/photo-assets`);
  assert.equal(upload.method, 'POST');
  assert.equal(upload.credentials, 'same-origin');
  assert.equal(upload.signal, signal);
  assert.equal(upload.headers['X-CSRF-TOKEN'], 'csrf');
  assert.equal(upload.headers['X-Edit-Lock-Token'], 'lease');
  assert.equal(upload.headers['If-Match'], undefined);
  assert.equal(upload.headers['Content-Type'], undefined);
  assert.ok(upload.body instanceof FormData);
  assert.deepEqual([...upload.body.keys()], ['file', 'metadata']);
  assert.equal(upload.body.get('file').name, file.name);
  assert.equal(upload.body.get('file').type, 'image/png');
  assert.equal(await upload.body.get('file').text(), 'photo bytes');
  const part = upload.body.get('metadata');
  assert.equal(part.type, 'application/json');
  assert.deepEqual(JSON.parse(await part.text()), {
    sourceUrl: 'https://example.org/photo',
    creatorName: null,
    sourceKind: 'CC0',
    workTitle: null,
    licenseName: 'CC0 1.0',
    licenseUrl: 'https://creativecommons.org/publicdomain/zero/1.0/',
    usageNote: '웹용 축소',
    rightsConfirmed: true,
  });
});

test('사진 차단은 편집권 없이 즉시 요청하며 재검수와 재공개는 권리 버전으로 보호함', async () => {
  const asset = { id: '7', rightsVersion: '12' };
  const { api, calls } = mock([
    json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' }),
    json(asset),
    json(asset),
    json(asset),
  ]);
  await api.updateRights('1', asset, 'block');
  await api.updateRights('1', asset, 'review', {
    sourceKind: 'SELF',
    creatorName: 'A',
    usageNote: '교토에서 직접 촬영',
    rightsConfirmed: true,
    evidence: new File(['proof'], 'proof.jpg', { type: 'image/jpeg' }),
  });
  await api.updateRights('1', asset, 'release');
  assert.equal(calls[1].headers['If-Match'], undefined);
  assert.equal(calls[2].headers['If-Match'], '"12"');
  assert.equal(calls[3].headers['If-Match'], '"12"');
  for (const call of calls.slice(1)) {
    assert.equal(call.headers['X-Edit-Lock-Token'], undefined);
    assert.equal(call.headers['X-CSRF-TOKEN'], 'csrf');
  }
  assert.equal(calls[2].body.get('evidence').name, 'proof.jpg');
  assert.equal(calls[2].body.has('file'), false);
  assert.equal(JSON.parse(await calls[2].body.get('metadata').text()).workTitle, null);
});

test('사진 오류는 원본 응답을 노출하거나 자동 재전송하지 않고 수동 재시도 때 CSRF를 갱신함', async () => {
  const { api, calls } = mock([
    json({ headerName: 'X-CSRF-TOKEN', token: 'old' }),
    json({ code: 'CSRF_INVALID' }, 403),
    json({ headerName: 'X-CSRF-TOKEN', token: 'new' }),
    json({ code: 'PAYLOAD_TOO_LARGE' }, 413),
    json({ code: 'UNSUPPORTED_MEDIA_TYPE' }, 415),
    json({ code: 'VALIDATION_FAILED', detail: 'private' }, 422),
  ]);
  const upload = () =>
    api.uploadPhoto('1', 'lease', new File(['x'], 'a.jpg'), {
      sourceUrl: 'https://example.org',
      rightsConfirmed: false,
    });
  await assert.rejects(upload(), { code: 'CSRF_INVALID' });
  assert.equal(calls.length, 2);
  await assert.rejects(upload(), /10 MiB/);
  assert.equal(calls[3].headers['X-CSRF-TOKEN'], 'new');
  assert.equal(JSON.parse(await calls[3].body.get('metadata').text()).rightsConfirmed, false);
  await assert.rejects(upload(), /WebP/);
  await assert.rejects(upload(), /사진의 출처/);
  assert.equal(calls.length, 6);
});

test('CSRF 발급 중 화면이 닫히면 늦은 토큰으로 사진을 전송하지 않음', async () => {
  const controller = new AbortController();
  const { api, calls } = mock([json({ headerName: 'X-CSRF-TOKEN', token: 'stale' })]);
  const pending = api.uploadPhoto(
    '1',
    'lease',
    new File(['x'], 'a.png'),
    { sourceUrl: 'https://example.org', rightsConfirmed: false },
    controller.signal,
  );
  controller.abort();
  await assert.rejects(pending, { name: 'AbortError' });
  assert.equal(calls.length, 1);
});
test('전국 공지는 국가별 버전으로 독립 승인하고 점검 목록과 이전 버전은 읽기 요청으로 조회함', async () => {
  const saved = json({ revisionId: '8' });
  saved.headers.set('etag', '"safety-JP-8"');
  const { api, calls } = mock([
    json({ items: [] }),
    json({ revisionId: '7' }),
    json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' }),
    saved,
  ]);
  await api.safetyChecks();
  await api.countrySafetyRevision('JP', '7');
  await api.publishCountrySafety('JP', '"safety-JP-7"', { reviewState: 'UNVERIFIED', items: [] });
  assert.equal(calls[0].url, '/api/v1/admin/safety-source-checks');
  assert.equal(calls[1].url, '/api/v1/admin/countries/JP/safety/revisions/7');
  assert.equal(calls[3].url, '/api/v1/admin/countries/JP/safety');
  assert.equal(calls[3].headers['If-Match'], '"safety-JP-7"');
  assert.equal(calls[3].headers['X-Edit-Lock-Token'], undefined);
});
test('게시 검사와 게시 요청에 초안 버전·CSRF·편집권을 함께 전달함', async () => {
  const { api, calls } = mock([
    json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' }),
    json({ canPublish: true }),
    json({ id: '1', visibility: 'PUBLIC' }, 201),
  ]);
  const expected = { expectedRevisionId: '9', expectedEditVersion: '2' };
  await api.previewDraft('1', 'lease', expected);
  await api.publishDraft('1', 'lease', expected);
  assert.equal(calls[1].url, '/api/v1/admin/cities/1/draft/preview');
  assert.equal(calls[2].url, '/api/v1/admin/cities/1/draft/publications');
  for (const call of calls.slice(1)) {
    assert.equal(call.method, 'POST');
    assert.equal(call.headers['X-CSRF-TOKEN'], 'csrf');
    assert.equal(call.headers['X-Edit-Lock-Token'], 'lease');
    assert.deepEqual(JSON.parse(call.body), expected);
  }
});

test('중복 후보 조회는 생성과 분리하고 누락·잘못된 응답을 등록 허용으로 해석하지 않음', async () => {
  const candidate = {
    id: '1',
    nameKo: '교토',
    nameEn: null,
    visibility: 'HIDDEN',
    nameMatch: true,
    coordinateMatch: false,
    coordinates: null,
  };
  const csrf = () => json({ headerName: 'X-CSRF-TOKEN', token: 'test' });
  const { api, calls } = mock([
    csrf(),
    json({ items: [candidate] }),
    csrf(),
    json({}),
    json({ items: [candidate, candidate] }),
    json({ items: [{ ...candidate, nameMatch: false }] }),
  ]);
  const body = { countryId: '1', nameKo: '교토', nameEn: null, coordinates: null, tagline: null };
  assert.deepEqual(await api.cityDuplicates(body), [candidate]);
  assert.equal(calls[1].url, '/api/v1/admin/cities/duplicates');
  assert.deepEqual(JSON.parse(calls[1].body), body);
  api.resetCsrf();
  for (let i = 0; i < 3; i++)
    await assert.rejects(api.cityDuplicates(body), { code: 'INVALID_RESPONSE' });
  assert.equal(calls[2].url, '/api/v1/admin/csrf');
});

function versionedCity(data, etag) {
  const response = json(data);
  response.headers.set('ETag', etag);
  return response;
}

test('도시 상태 변경과 삭제는 도시 버전, 폐기는 초안 버전을 전달함', async () => {
  const { city } = created;
  const prepared = { ...city, visibility: 'PREPARING' };
  const { api, calls } = mock([
    versionedCity(city, '"initial"'),
    json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' }),
    versionedCity(prepared, '"prepared"'),
    new Response(null, { status: 204 }),
    new Response(null, { status: 204 }),
  ]);
  const signal = new AbortController().signal;
  const snapshot = await api.cityVersion(city.id, signal);
  assert.deepEqual(snapshot, { data: city, etag: '"initial"' });
  assert.equal(calls[0].signal, signal);
  const updated = await api.changeVisibility(city.id, 'token', snapshot.etag, 'PREPARING', signal);
  assert.deepEqual(updated, { data: prepared, etag: '"prepared"' });
  await api.discardDraft(city.id, 'token', '"draft-2-1"', signal);
  await api.deleteCity(city.id, 'token', updated.etag, signal);
  const path = '/api/v1/admin/cities/' + city.id;
  assert.deepEqual(
    calls.slice(2).map((c) => [c.method, c.url, c.headers['If-Match'], c.body]),
    [
      ['PATCH', path, '"initial"', '{"visibility":"PREPARING"}'],
      ['DELETE', path + '/draft', '"draft-2-1"', undefined],
      ['DELETE', path, '"prepared"', undefined],
    ],
  );
  for (const call of calls.slice(2)) {
    assert.equal(call.signal, signal);
    assert.equal(call.headers['X-Edit-Lock-Token'], 'token');
    assert.equal(call.headers['X-CSRF-TOKEN'], 'csrf');
  }
});

test('잘못된 도시 버전·다른 도시·요청과 다른 상태·삭제 응답은 성공 처리하지 않음', async () => {
  const { city } = created;
  const { api, calls } = mock([
    json(city),
    versionedCity(city, 'W/"stale"'),
    versionedCity({ ...city, id: '3' }, '"wrong"'),
    versionedCity({ ...city, country: null }, '"missing-country"'),
    versionedCity({ ...city, nameKo: {} }, '"bad-name"'),
    json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' }),
    versionedCity(city, '"wrong-vis"'),
    json({}),
    json({ code: 'INITIAL_DRAFT_REQUIRED' }, 409),
  ]);
  await assert.rejects(api.changeVisibility(city.id, 'lock', '"1"', 'PUBLIC'), {
    code: 'INVALID_VISIBILITY',
  });
  for (let i = 0; i < 5; i++)
    await assert.rejects(api.cityVersion(city.id), { code: 'INVALID_RESPONSE' });
  await assert.rejects(api.changeVisibility(city.id, 'lock', '"1"', 'PREPARING'), {
    code: 'INVALID_RESPONSE',
  });
  await assert.rejects(api.deleteCity(city.id, 'lock', '"1"'), { code: 'INVALID_RESPONSE' });
  await assert.rejects(api.discardDraft(city.id, 'lock', '"draft-2-1"'), {
    code: 'INITIAL_DRAFT_REQUIRED',
    status: 409,
  });
  assert.equal(calls.length, 9);
});

test('전체 감사 이력은 도시 필터를 생략하고 개별 조회·상세·커서를 유지함', async () => {
  const page = { items: [], nextCursor: null };
  const { api, calls } = mock([json(page), json(page), json({ id: '8' })]);
  const signal = new AbortController().signal;
  await api.cityAudit(null, 'next+/=', signal);
  await api.cityAudit('9007199254740993', null, signal);
  await api.auditEvent('8', signal);
  assert.deepEqual(
    calls.map((c) => c.url),
    [
      '/api/v1/admin/audit-events?limit=20&cursor=next%2B%2F%3D',
      '/api/v1/admin/audit-events?cityRefId=9007199254740993&limit=20',
      '/api/v1/admin/audit-events/8',
    ],
  );
  assert.ok(calls.every((c) => c.signal === signal && c.method === 'GET'));
});

test('세션 교체 중 CSRF 발급이 끝나도 이전 승인의 편집권을 요청하지 않음', async () => {
  const controller = new AbortController();
  const calls = [];
  const api = createAdminApi(async (url) => {
    calls.push(url);
    controller.abort();
    return json({ headerName: 'X-CSRF-TOKEN', token: 'stale' });
  });
  await assert.rejects(api.acquireLock('1', 'editor', controller.signal), { name: 'AbortError' });
  assert.deepEqual(calls, ['/api/v1/admin/csrf']);
});
