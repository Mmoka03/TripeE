import test from 'node:test';
import assert from 'node:assert/strict';
import { AdminApiError, createAdminApi } from './adminApi.js';
import { runCityAction } from './cityLifecycle.js';

test('실제 API 호출 순서에서 늦게 받은 편집권을 반환하고 삭제 응답 유실 시 재전송하지 않음', async () => {
  for (const cancelAtLock of [true, false]) {
    const controller = new AbortController();
    const calls = [];
    const path = '/api/v1/admin/cities/3';
    const { snapshot } = setup();
    const api = createAdminApi(async (url, { method, headers, signal }) => {
      calls.push([method, url, headers['X-Edit-Lock-Token'], signal]);
      if (url.endsWith('/csrf'))
        return Response.json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' });
      if (method === 'GET')
        return Response.json(snapshot.data, { headers: { ETag: snapshot.etag } });
      if (method === 'POST') {
        if (cancelAtLock) controller.abort();
        return Response.json({ cityId: '3', leaseToken: 'issued' }, { status: 201 });
      }
      if (url === path) throw new TypeError('connection lost');
      return new Response(null, { status: 204 });
    });
    const original = await api.cityVersion('3');
    await assert.rejects(
      runCityAction(api, original, 'DELETE', controller.signal),
      cancelAtLock ? { code: 'ACTION_CANCELLED' } : { kind: 'unknown', code: 'NETWORK_ERROR' },
    );
    assert.deepEqual(
      calls.map(([method, url]) => [method, url]),
      [
        ['GET', path],
        ['GET', '/api/v1/admin/csrf'],
        ['POST', path + '/edit-lock'],
        ...(cancelAtLock
          ? []
          : [
              ['GET', path],
              ['DELETE', path],
            ]),
        ['DELETE', path + '/edit-lock'],
      ],
    );
    assert.deepEqual(calls.at(-1).slice(2), ['issued', undefined]);
  }
});

function setup(overrides = {}) {
  const snapshot = {
    data: {
      id: '3',
      country: { id: '1', nameKo: '일본', nameEn: 'Japan', code: 'JP' },
      nameKo: '교토',
      nameEn: 'Kyoto',
      visibility: 'PUBLIC',
      publishedRevisionId: '8',
      draftRevisionId: '9',
      draftEditVersion: '0',
    },
    etag: '"city"',
  };
  const lease = { cityId: '3', leaseToken: 'token' };
  const draft = { data: { cityId: '3', revisionId: '9', editVersion: '0' }, etag: '"draft-9-0"' };
  const calls = [];
  const api = {};
  for (const [name, result] of Object.entries({
    acquireLock: lease,
    lock: null,
    resumeLock: null,
    cityVersion: snapshot,
    draft,
    changeVisibility: null,
    deleteCity: null,
    discardDraft: null,
    releaseLock: null,
  })) {
    api[name] = async (...args) => {
      calls.push([name, ...args]);
      return overrides[name] ? overrides[name](result, ...args) : result;
    };
  }
  return { api, snapshot, calls, names: () => calls.map(([name]) => name) };
}

const reject = (status, code) => () => {
  throw new AdminApiError(status, code, '서버 오류');
};

test('상태 변경은 확인 시 새 편집권을 얻고 도시 버전을 재검사한 뒤 반납함', async () => {
  for (const action of ['HIDDEN', 'PREPARING']) {
    const { api, snapshot, calls, names } = setup();
    assert.deepEqual(calls, []);
    assert.deepEqual(await runCityAction(api, snapshot, action), { releaseFailed: false });
    assert.deepEqual(names(), ['acquireLock', 'cityVersion', 'changeVisibility', 'releaseLock']);
    assert.match(calls[0][2], /^[0-9a-f-]{36}$/);
    assert.deepEqual(calls[2].slice(1, 5), ['3', 'token', '"city"', action]);
    assert.deepEqual(calls[3], ['releaseLock', '3', 'token']);
  }
});

test('도시 삭제가 확정되면 서버가 제거한 편집권에 다시 요청하지 않음', async () => {
  const { api, snapshot, calls, names } = setup();
  await runCityAction(api, snapshot, 'DELETE');
  assert.deepEqual(names(), ['acquireLock', 'cityVersion', 'deleteCity']);
  assert.deepEqual(calls[2].slice(1, 4), ['3', 'token', '"city"']);
});

test('초안 폐기는 편집권으로 초안을 읽고 처음 확인한 초안과 같은 경우에만 초안 ETag를 보냄', async () => {
  const { api, snapshot, calls, names } = setup();
  await runCityAction(api, snapshot, 'DISCARD');
  assert.deepEqual(names(), ['acquireLock', 'cityVersion', 'draft', 'discardDraft', 'releaseLock']);
  assert.deepEqual(calls[2].slice(1, 3), ['3', 'token']);
  assert.deepEqual(calls[3].slice(1, 4), ['3', 'token', '"draft-9-0"']);
});

test('최초 초안 폐기와 직접 공개 전환은 편집권도 요청하지 않음', async () => {
  for (const visibility of ['HIDDEN', 'PREPARING']) {
    const { api, snapshot, calls } = setup();
    Object.assign(snapshot.data, { visibility, publishedRevisionId: null });
    await assert.rejects(runCityAction(api, snapshot, 'DISCARD'), {
      status: 409,
      code: 'INITIAL_DRAFT_REQUIRED',
    });
    await assert.rejects(runCityAction(api, snapshot, 'PUBLIC'), { code: 'INVALID_ACTION' });
    assert.deepEqual(calls, []);
  }
});

test('처음 본 도시 버전이 바뀌면 모든 작업을 중단하고 편집권을 반환함', async () => {
  for (const action of ['HIDDEN', 'PREPARING', 'DELETE', 'DISCARD']) {
    const { api, snapshot, names } = setup({
      cityVersion: (value) => ({ ...value, etag: '"new"' }),
    });
    await assert.rejects(runCityAction(api, snapshot, action), { kind: 'changed', status: 412 });
    assert.deepEqual(names(), ['acquireLock', 'cityVersion', 'releaseLock']);
  }
});

test('초안 도시·리비전·편집 버전이 다르면 폐기하지 않음', async () => {
  for (const change of [{ cityId: '4' }, { revisionId: '10' }, { editVersion: '1' }]) {
    const { api, snapshot, names } = setup({
      draft: (value) => ({ ...value, data: { ...value.data, ...change } }),
    });
    await assert.rejects(runCityAction(api, snapshot, 'DISCARD'), { kind: 'changed' });
    assert.deepEqual(names(), ['acquireLock', 'cityVersion', 'draft', 'releaseLock']);
  }
});

test('상세를 떠나거나 세션이 바뀌면 실행을 중단하고 획득한 잠금만 반납함', async () => {
  for (const step of ['before', 'acquireLock', 'cityVersion', 'draft']) {
    const controller = new AbortController();
    if (step === 'before') controller.abort();
    const { api, snapshot, names } = setup({
      [step]: (value) => {
        controller.abort();
        return value;
      },
    });
    await assert.rejects(runCityAction(api, snapshot, 'DISCARD', controller.signal), {
      code: 'ACTION_CANCELLED',
    });
    assert.ok(!names().includes('discardDraft'));
    if (step === 'before') assert.deepEqual(names(), []);
    else assert.equal(names().at(-1), 'releaseLock');
  }
});

test('같은 상세 확인 버튼 연타 시 편집권과 변경 요청을 한 번만 전송함', async () => {
  const { api, snapshot, names } = setup();
  const pending = runCityAction(api, snapshot, 'HIDDEN');
  await assert.rejects(runCityAction(api, snapshot, 'DELETE'), { code: 'ACTION_PENDING' });
  await pending;
  assert.deepEqual(names(), ['acquireLock', 'cityVersion', 'changeVisibility', 'releaseLock']);
});

test('편집권 충돌·세션 만료·삭제·버전 변경·처리 거절을 구분함', async () => {
  for (const [step, status, code, kind] of [
    ['acquireLock', 409, 'EDIT_LOCK_HELD', 'locked'],
    ['acquireLock', 401, 'SESSION_EXPIRED', 'auth'],
    ['cityVersion', 404, 'CITY_NOT_FOUND', 'missing'],
    ['cityVersion', 503, 'NETWORK_ERROR', 'failed'],
    ['changeVisibility', 412, 'RESOURCE_VERSION_MISMATCH', 'changed'],
    ['changeVisibility', 409, 'PREPARING_REQUIRES_REVISION', 'failed'],
    ['changeVisibility', 403, 'CSRF_INVALID', 'auth'],
  ]) {
    const { api, snapshot, names } = setup({ [step]: reject(status, code) });
    await assert.rejects(runCityAction(api, snapshot, 'PREPARING'), { kind, status, code });
    assert.equal(names().includes('releaseLock'), step !== 'acquireLock');
    assert.equal(names().filter((name) => name === step).length, 1);
  }
});

test('응답 유실이나 비정상 응답은 재전송하지 않고 반납 오류가 나도 미확정으로 유지함', async () => {
  for (const [action, step, code] of [
    ['HIDDEN', 'changeVisibility', 'INVALID_RESPONSE'],
    ['DELETE', 'deleteCity', 'NETWORK_ERROR'],
    ['DISCARD', 'discardDraft', 'NETWORK_ERROR'],
  ]) {
    const { api, snapshot, names } = setup({
      [step]: reject(503, code),
      releaseLock: reject(503, 'NETWORK_ERROR'),
    });
    await assert.rejects(runCityAction(api, snapshot, action), {
      code,
      kind: 'unknown',
      releaseFailed: true,
    });
    assert.equal(names().filter((name) => name === step).length, 1);
    assert.equal(names().at(-1), 'releaseLock');
  }
});

test('정상 변경 후 반납만 실패하면 성공 결과에 별도로 표시함', async () => {
  const { api, snapshot } = setup({ releaseLock: reject(503, 'NETWORK_ERROR') });
  assert.deepEqual(await runCityAction(api, snapshot, 'DISCARD'), { releaseFailed: true });
});

test('발급 응답만 유실되면 동일 도시·본인·요청 UUID를 대조해 반납하고 도시 작업은 중단함', async () => {
  for (const action of ['HIDDEN', 'PREPARING', 'DELETE', 'DISCARD']) {
    const { snapshot } = setup();
    const calls = [];
    const path = '/api/v1/admin/cities/3/edit-lock';
    const owner = { id: '7' };
    let original;
    const api = createAdminApi(async (url, { method, body, headers }) => {
      if (url.endsWith('/csrf'))
        return Response.json({ headerName: 'X-CSRF-TOKEN', token: 'csrf' });
      calls.push([method, url, headers['X-Edit-Lock-Token']]);
      if (url === path && method === 'POST') {
        original = JSON.parse(body).editorInstanceId;
        throw new TypeError('connection lost');
      }
      if (method === 'GET')
        return Response.json({ isLocked: true, owner, editorInstanceId: original });
      if (url.endsWith('/resumptions')) {
        const { expectedEditorInstanceId, editorInstanceId } = JSON.parse(body);
        assert.equal(expectedEditorInstanceId, original);
        assert.notEqual(editorInstanceId, original);
        return Response.json({ cityId: '3', owner, editorInstanceId, leaseToken: 'recovered' });
      }
      return new Response(null, { status: 204 });
    });
    await assert.rejects(runCityAction(api, snapshot, action, undefined, '7'), {
      kind: 'failed',
      releaseFailed: false,
      message: /반납/,
    });
    assert.deepEqual(calls, [
      ['POST', path, undefined],
      ['GET', path, undefined],
      ['POST', path + '/resumptions', undefined],
      ['DELETE', path, 'recovered'],
    ]);
  }
});

function lostLease(overrides = {}) {
  let instance;
  const owner = { id: '7' };
  return setup({
    acquireLock: (_, id, uuid) => {
      instance = uuid;
      throw new AdminApiError(502, 'INVALID_RESPONSE', '응답 유실');
    },
    lock: () => ({ isLocked: true, owner, editorInstanceId: instance, ...overrides.view }),
    resumeLock: (_, cityId, expected, editorInstanceId) => ({
      cityId,
      owner,
      editorInstanceId,
      leaseToken: 'new',
      ...overrides.lease,
    }),
    ...overrides,
  });
}

test('다른 창·계정·도시 또는 만료된 잠금은 재개하거나 반납하지 않음', async () => {
  for (const view of [
    { editorInstanceId: crypto.randomUUID() },
    { owner: { id: '8' } },
    { cityId: '4' },
    { isLocked: false },
  ]) {
    const { api, snapshot, names } = lostLease({ view });
    await assert.rejects(runCityAction(api, snapshot, 'DELETE', undefined, '7'), {
      kind: view.isLocked === false ? 'failed' : 'locked',
    });
    assert.deepEqual(names(), ['acquireLock', 'lock']);
  }
});

test('재개 응답의 관리자·도시·새 UUID·토큰이 맞지 않으면 그 토큰을 사용하지 않음', async () => {
  for (const lease of [
    { editorInstanceId: crypto.randomUUID() },
    { owner: { id: '8' } },
    { cityId: '4' },
    { leaseToken: ' ' },
  ]) {
    const { api, snapshot, names } = lostLease({ lease });
    await assert.rejects(runCityAction(api, snapshot, 'PREPARING', undefined, '7'), {
      code: 'INVALID_RESPONSE',
      releaseFailed: true,
    });
    assert.deepEqual(names(), ['acquireLock', 'lock', 'resumeLock']);
  }
});

test('발급 거절은 그대로 전파하고 회수 중 인증 만료·충돌·연결 실패에도 재전송하지 않음', async () => {
  for (const [step, status, code, kind, releaseFailed] of [
    ['acquireLock', 401, 'SESSION_EXPIRED', 'auth', false],
    ['acquireLock', 403, 'FORBIDDEN', 'auth', false],
    ['acquireLock', 409, 'EDIT_LOCK_HELD', 'locked', false],
    ['lock', 401, 'SESSION_EXPIRED', 'auth', true],
    ['lock', 503, 'NETWORK_ERROR', 'failed', true],
    ['resumeLock', 403, 'CSRF_INVALID', 'auth', true],
    ['resumeLock', 409, 'EDIT_LOCK_CHANGED', 'locked', false],
    ['resumeLock', 409, 'EDIT_LOCK_NOT_OWNED', 'locked', false],
    ['resumeLock', 503, 'NETWORK_ERROR', 'failed', true],
    ['releaseLock', 503, 'NETWORK_ERROR', 'failed', true],
  ]) {
    const { api, snapshot, names } = lostLease({ [step]: reject(status, code) });
    await assert.rejects(runCityAction(api, snapshot, 'HIDDEN', undefined, '7'), {
      status,
      code,
      kind,
      releaseFailed,
    });
    const order = ['acquireLock', 'lock', 'resumeLock', 'releaseLock'];
    assert.deepEqual(names(), order.slice(0, order.indexOf(step) + 1));
  }
});

test('작업 도중 취소해도 유실된 본인 편집권만 회수함', async () => {
  const controller = new AbortController();
  const { api, snapshot, names } = lostLease();
  const pending = runCityAction(api, snapshot, 'DISCARD', controller.signal, '7');
  controller.abort();
  await assert.rejects(pending, { code: 'ACTION_CANCELLED', releaseFailed: false });
  assert.deepEqual(names(), ['acquireLock', 'lock', 'resumeLock', 'releaseLock']);
});

test('발급 시간이 지나 조회 후에야 발급된 경우 원래 토큰을 반납하고 변경을 실행하지 않음', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let resolve;
  const { api, snapshot, names, calls } = lostLease({
    acquireLock: () =>
      new Promise((done) => {
        resolve = done;
      }),
    view: { isLocked: false },
  });
  const pending = runCityAction(api, snapshot, 'DELETE', undefined, '7');
  t.mock.timers.tick(12000);
  await assert.rejects(pending, { code: 'LOCK_TIMEOUT' });
  assert.deepEqual(names(), ['acquireLock', 'lock']);
  resolve({ cityId: '3', owner: { id: '7' }, editorInstanceId: calls[0][2], leaseToken: 'late' });
  await new Promise(setImmediate);
  assert.deepEqual(calls.slice(2), [['releaseLock', '3', 'late']]);
});

test('재개 지연 시 화면 대기를 끝내고 늦게 받은 새 토큰은 반납함', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let resolve;
  const { api, snapshot, names, calls } = lostLease({
    resumeLock: () =>
      new Promise((done) => {
        resolve = done;
      }),
  });
  const pending = runCityAction(api, snapshot, 'HIDDEN', undefined, '7');
  await new Promise(setImmediate);
  assert.deepEqual(names(), ['acquireLock', 'lock', 'resumeLock']);
  t.mock.timers.tick(8000);
  await assert.rejects(pending, { code: 'LOCK_TIMEOUT', releaseFailed: true });
  resolve({ cityId: '3', owner: { id: '7' }, editorInstanceId: calls[2][3], leaseToken: 'late' });
  await new Promise(setImmediate);
  assert.deepEqual(calls.slice(3), [['releaseLock', '3', 'late']]);
});

test('정상 발급은 현재 관리자와 UUID를 확인 후 추가 조회·재개 없이 처리함', async () => {
  const { api, snapshot, names } = setup({
    acquireLock: (lease, id, editorInstanceId) => ({
      ...lease,
      owner: { id: '7' },
      editorInstanceId,
    }),
  });
  await runCityAction(api, snapshot, 'HIDDEN', undefined, '7');
  assert.deepEqual(names(), ['acquireLock', 'cityVersion', 'changeVisibility', 'releaseLock']);
});

test('발급 지연 중 요청 UUID가 일치해 회수하면 뒤늦은 구 토큰으로 다시 반납하지 않음', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let instance;
  let resolve;
  const { api, snapshot, calls, names } = lostLease({
    acquireLock: (_, id, uuid) =>
      new Promise((done) => {
        instance = uuid;
        resolve = done;
      }),
    lock: () => ({ isLocked: true, owner: { id: '7' }, editorInstanceId: instance }),
  });
  const pending = runCityAction(api, snapshot, 'DELETE', undefined, '7');
  t.mock.timers.tick(12000);
  await assert.rejects(pending, { code: 'LOCK_RECOVERED', releaseFailed: false });
  resolve({ cityId: '3', owner: { id: '7' }, editorInstanceId: instance, leaseToken: 'old' });
  await new Promise(setImmediate);
  assert.deepEqual(names(), ['acquireLock', 'lock', 'resumeLock', 'releaseLock']);
  assert.deepEqual(calls.at(-1), ['releaseLock', '3', 'new']);
});

test('회수 조회가 시간 안에 끝나지 않으면 늦게 같은 UUID를 확인해도 재개하지 않음', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let resolve;
  const { api, snapshot, calls, names } = lostLease({
    lock: () =>
      new Promise((done) => {
        resolve = done;
      }),
  });
  const pending = runCityAction(api, snapshot, 'PREPARING', undefined, '7');
  await new Promise(setImmediate);
  t.mock.timers.tick(5000);
  await assert.rejects(pending, { code: 'LOCK_TIMEOUT', releaseFailed: true });
  resolve({ isLocked: true, owner: { id: '7' }, editorInstanceId: calls[0][2] });
  await new Promise(setImmediate);
  assert.deepEqual(names(), ['acquireLock', 'lock']);
});
