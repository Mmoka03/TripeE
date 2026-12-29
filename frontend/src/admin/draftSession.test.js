import test from 'node:test';
import assert from 'node:assert/strict';
import { DraftSession } from './draftSession.js';
import { rightsViolation } from './photoPolicy.js';
import {
  changeContentItem,
  contentItemKey,
  contentRemovalPrompt,
  draftToForm,
  draftToWrite,
  linkContentSource,
  newContentItem,
  safetyPublicationIssue,
  safetyToWrite,
  validateDraftForm,
  publicPreviewItems,
} from './draftModel.js';

test('게시 미리보기에는 선정된 경험 상위 세 개와 다른 종류의 선정 항목 전체가 표시됨', () => {
  const items = ['EXPERIENCE', 'ARRIVAL'].flatMap((kind) =>
    [4, 2, 0, 1, 3].map((displayOrder) => ({ kind, displayOrder, isSelected: displayOrder !== 0 })),
  );
  const preview = publicPreviewItems(items);
  assert.deepEqual(
    preview.map(({ kind, displayOrder }) => [kind, displayOrder]),
    [
      ['EXPERIENCE', 1],
      ['EXPERIENCE', 2],
      ['EXPERIENCE', 3],
      ['ARRIVAL', 1],
      ['ARRIVAL', 2],
      ['ARRIVAL', 3],
      ['ARRIVAL', 4],
    ],
  );
});

const fixture = () => ({
  cityId: '1',
  revisionId: '9',
  editVersion: '1',
  nameKo: '교토',
  nameEn: 'Kyoto',
  tagline: '산책하기 좋은 도시',
  coordinates: { latitude: 35, longitude: 135 },
  tagIds: ['2'],
  photos: [
    { asset: { id: '5', imageUrl: '/photo' }, displayOrder: 1, altText: '풍경', caption: null },
  ],
  contentItems: [
    {
      id: '9007199254740993',
      kind: 'EXPERIENCE',
      title: '산책',
      body: '골목을 걸어요.',
      displayOrder: 1,
      isSelected: true,
      sources: [
        {
          sourceDocument: { id: '3', url: 'https://example.com' },
          evidenceNote: '원문 근거',
          checkedAt: '2026-11-23T00:00:00Z',
          checkedBy: { id: '1' },
        },
      ],
    },
  ],
  safetyDraft: null,
  updatedAt: '2026-11-23T00:00:00Z',
});
const failure = (status, code) => Object.assign(new Error(code), { status, code });

test('빈 초안에서 게시 필수 네 종류와 선택 항목을 추가하고 화면 키 없이 저장함', async () => {
  const { editor, calls } = setup({
    draft: async () => ({ data: { ...fixture(), contentItems: [] }, etag: '"draft-9-1"' }),
  });
  await editor.open();
  const kinds = ['EXPERIENCE', 'VISIT_PERIOD', 'ARRIVAL', 'LOCAL_TRANSPORT', 'CONSIDERATION'];
  for (const kind of kinds) {
    editor.change((form) => ({
      ...form,
      contentItems: [...form.contentItems, newContentItem(form.contentItems, kind)],
    }));
  }
  assert.equal(editor.state.dirty, true);
  assert.equal(calls.length, 0);
  assert.deepEqual(
    publicPreviewItems(editor.state.form.contentItems).map((item) => item.kind),
    kinds,
  );
  await editor.save();
  assert.deepEqual(
    calls[0][2].contentItems,
    kinds.map((kind) => ({
      id: null,
      kind,
      title: null,
      body: null,
      isSelected: true,
      displayOrder: 1,
      sources: [],
    })),
  );
});

test('새 항목은 같은 종류의 마지막 순서 뒤에 붙고 다른 항목을 취소해도 삽화와 키를 유지함', () => {
  const form = draftToForm(fixture());
  const saved = form.contentItems[0];
  saved.displayOrder = '7';
  const arrival = newContentItem(form.contentItems, 'ARRIVAL');
  arrival.displayOrder = '20';
  form.contentItems.push(arrival);
  const first = newContentItem(form.contentItems, 'EXPERIENCE');
  form.contentItems.push(first);
  const second = newContentItem(form.contentItems, 'EXPERIENCE');
  form.contentItems.push(second);
  assert.equal(first.displayOrder, 8);
  assert.equal(second.displayOrder, 9);
  assert.equal(contentItemKey(saved), saved.id);
  assert.equal(new Set(form.contentItems.map(contentItemKey)).size, 4);
  const key = contentItemKey(second);
  form.contentItems = form.contentItems
    .filter((item) => item !== first)
    .map((item) => (contentItemKey(item) === key ? { ...item, illustrationCode: 'MARKET' } : item));
  assert.equal(contentItemKey(form.contentItems.at(-1)), key);
  const written = draftToWrite(form).contentItems;
  assert.deepEqual(
    written.map((item) => item.illustrationCode),
    [undefined, undefined, 'MARKET'],
  );
  assert.equal(written[2].id, null);
  assert.equal(Object.hasOwn(written[2], 'editKey'), false);
});

test('출처 연결·해제를 실제 항목 갱신 경로로 반영하고 문안 변경 시 다시 검토함', () => {
  const form = draftToForm(fixture());
  const item = newContentItem(form.contentItems, 'VISIT_PERIOD');
  form.contentItems.push(item);
  const doc = { id: '8', title: '운영 안내', url: 'https://example.org/info' };
  const change = (key, value) => {
    form.contentItems = changeContentItem(form.contentItems, 1, key, value);
  };
  const sources = () => form.contentItems[1].sources;
  change('sources', linkContentSource(sources(), doc));
  change('sources', linkContentSource(sources(), { ...doc }));
  const links = () => draftToWrite(form).contentItems.at(-1).sources;
  assert.deepEqual(links(), [{ sourceDocumentId: '8', evidenceNote: null, reviewAction: 'KEEP' }]);
  change('sources', [{ ...sources()[0], reviewAction: 'CONFIRM' }]);
  assert.match(validateDraftForm(form).join(' '), /근거 메모/);
  change('sources', [{ ...sources()[0], evidenceNote: '운영 기간 대조' }]);
  assert.deepEqual(validateDraftForm(form), []);
  assert.equal(links()[0].reviewAction, 'CONFIRM');
  change('body', '새 문안');
  assert.equal(links()[0].reviewAction, 'KEEP');
  change(
    'sources',
    sources().filter((entry) => entry.sourceDocument.id !== doc.id),
  );
  assert.deepEqual(links(), []);
  assert.equal(form.contentItems[0].sources.length, 1);
});

test('빈 항목만 바로 취소하고 작성 중인 항목과 저장된 항목은 제거 전에 확인함', () => {
  const item = newContentItem([], 'EXPERIENCE');
  assert.equal(contentRemovalPrompt(item), null);
  for (const patch of [
    { title: '시장' },
    { body: '본문' },
    { illustrationCode: 'MARKET' },
    { sources: linkContentSource([], { id: '8' }) },
  ]) {
    assert.match(contentRemovalPrompt({ ...item, ...patch }), /취소/);
  }
  assert.match(contentRemovalPrompt({ ...item, id: '5' }), /삭제/);
});

test('삽화 변경과 명시적 해제는 경험에만 전송하고 구버전의 필드 생략을 보존함', () => {
  const form = draftToForm(fixture());
  const item = form.contentItems[0];
  const written = () => draftToWrite(form).contentItems[0];
  assert.equal(Object.hasOwn(written(), 'illustrationCode'), false);
  item.illustrationCode = 'MARKET';
  assert.equal(written().illustrationCode, 'MARKET');
  item.illustrationCode = null;
  assert.equal(written().illustrationCode, null);
  item.kind = 'ARRIVAL';
  assert.equal(Object.hasOwn(written(), 'illustrationCode'), false);
});
test('브라우저 타이머에 편집 객체를 this로 전달하지 않음', () => {
  const originalSet = globalThis.setTimeout;
  const originalClear = globalThis.clearTimeout;
  try {
    globalThis.setTimeout = function () {
      assert.ok(this === undefined || this === globalThis);
      return 1;
    };
    globalThis.clearTimeout = function () {
      assert.ok(this === undefined || this === globalThis);
    };
    const editor = new DraftSession({}, '1');
    editor.armLease({ serverTime: '2026-11-26T00:00:00Z', expiresAt: '2026-11-26T00:05:00Z' });
    editor.dispose();
  } finally {
    globalThis.setTimeout = originalSet;
    globalThis.clearTimeout = originalClear;
  }
});
function setup(overrides = {}) {
  let draft = fixture();
  let version = 1;
  const calls = [];
  const lease = {
    leaseToken: 'test-token',
    editorInstanceId: 'old-editor',
    serverTime: '2026-11-25T00:00:00Z',
    expiresAt: '2026-11-25T00:05:00Z',
  };
  const api = {
    lock: async () => ({ isLocked: false }),
    acquireLock: async () => lease,
    resumeLock: async () => lease,
    draft: async () => ({ data: structuredClone(draft), etag: `"draft-9-${version}"` }),
    tags: async () => ({ items: [] }),
    heartbeat: async () => lease,
    releaseLock: async (...args) => calls.push(['release', ...args]),
    saveDraft: async (id, token, etag, write) => {
      calls.push(['save', etag, write]);
      version++;
      draft = {
        ...draft,
        ...write,
        photos: fixture().photos,
        contentItems: fixture().contentItems,
        editVersion: String(version),
      };
      return { data: structuredClone(draft), etag: `"draft-9-${version}"` };
    },
    previewDraft: async (id, token, expected) => {
      calls.push(['preview', expected]);
      return {
        revisionId: draft.revisionId,
        editVersion: draft.editVersion,
        draft: structuredClone(draft),
        effectiveSafety: { reviewState: 'UNVERIFIED', items: [] },
        canPublish: true,
        violations: [],
      };
    },
    publishDraft: async (id, token, expected) => {
      calls.push(['publish', expected]);
      return {
        id,
        nameKo: draft.nameKo,
        visibility: 'PUBLIC',
        draftRevisionId: null,
        publishedRevisionId: draft.revisionId,
      };
    },
    ...overrides,
  };
  const timers = new Map();
  let nextTimer = 0;
  const editor = new DraftSession(api, '1', {
    uuid: () => 'new-editor',
    schedule: (fn, delay) => {
      timers.set(++nextTimer, { fn, delay });
      return nextTimer;
    },
    cancel: (id) => timers.delete(id),
  });
  return { editor, api, calls, timers, lease };
}

const uploaded = {
  id: '9007199254740993',
  cityId: '1',
  imageUrl: '/api/v1/media/photo-assets/9007199254740993',
};
const photoFile = new File(['photo'], 'kyoto.jpg', { type: 'image/jpeg' });
const metadata = { sourceUrl: 'https://example.org/photo', rightsConfirmed: false };

test('새 사진은 미저장 폼의 마지막 순서로 추가하고 별도 저장에서만 기존 ETag로 연결함', async () => {
  const { editor, calls } = setup({
    uploadPhoto: async (id, token, file, fields) => {
      assert.equal(id, '1');
      assert.equal(token, 'test-token');
      assert.equal(file, photoFile);
      assert.equal(fields, metadata);
      return uploaded;
    },
  });
  await editor.open();
  editor.change((form) => ({
    ...form,
    tagline: '미저장 소개',
    photos: [
      { ...form.photos[0], displayOrder: '7', caption: '미저장 사진 설명' },
      { asset: { id: '6' }, displayOrder: 2, altText: '시장', caption: null },
    ],
  }));
  const before = structuredClone(editor.state.form);
  const description = { altText: '새 사진', caption: '촬영 장소' };
  assert.equal(await editor.uploadPhoto(photoFile, metadata, description), true);
  assert.deepEqual(editor.state.form, {
    ...before,
    photos: [...before.photos, { asset: uploaded, displayOrder: 8, ...description }],
  });
  assert.equal(editor.state.dirty, true);
  assert.equal(editor.state.phase, 'editing');
  assert.deepEqual(calls, []);
  assert.equal(await editor.publish(), false);
  assert.equal(await editor.save(), true);
  assert.equal(calls.length, 1);
  assert.equal(calls[0][0], 'save');
  assert.equal(calls[0][1], '"draft-9-1"');
  assert.deepEqual(calls[0][2].photos.at(-1), {
    photoAssetId: uploaded.id,
    displayOrder: 8,
    ...description,
  });
  editor.dispose();
});

test('첫 사진은 1번이고 업로드 도중 연타·저장·게시·편집 종료를 차단함', async () => {
  let finish;
  let attempts = 0;
  const { editor, calls } = setup({
    draft: async () => ({ data: { ...fixture(), photos: [] }, etag: '"draft-9-1"' }),
    uploadPhoto: () => {
      attempts++;
      return new Promise((resolve) => {
        finish = resolve;
      });
    },
  });
  await editor.open();
  await editor.preparePublication();
  const pending = editor.uploadPhoto(photoFile, metadata);
  assert.equal(editor.state.phase, 'uploading');
  assert.equal(editor.running, true);
  assert.equal(await editor.uploadPhoto(photoFile, metadata), false);
  assert.equal(await editor.save(), false);
  assert.equal(await editor.preparePublication(), false);
  assert.equal(await editor.publish(), false);
  assert.equal(await editor.close(), false);
  assert.equal(attempts, 1);
  finish(uploaded);
  assert.equal(await pending, true);
  assert.equal(editor.state.preview, null);
  assert.deepEqual(editor.state.form.photos, [
    { asset: uploaded, displayOrder: 1, altText: '', caption: '' },
  ]);
  assert.deepEqual(
    calls.map(([op]) => op),
    ['preview'],
  );
  editor.dispose();
});

test('업로드 실패 시 기존 입력·버전을 유지하고 사진만 수동으로 재시도할 수 있음', async () => {
  let attempts = 0;
  const { editor, calls } = setup({
    uploadPhoto: async () => {
      if (++attempts === 1) throw failure(503, 'NETWORK_ERROR');
      return uploaded;
    },
  });
  await editor.open();
  editor.change((form) => ({ ...form, nameKo: '편집 중' }));
  const before = structuredClone(editor.state.form);
  assert.equal(await editor.uploadPhoto(photoFile, metadata), false);
  assert.deepEqual(editor.state.form, before);
  assert.equal(editor.state.dirty, true);
  assert.equal(editor.state.uncertain, false);
  assert.equal(editor.state.phase, 'editing');
  assert.equal(editor.running, false);
  assert.deepEqual(editor.state.errors, ['NETWORK_ERROR']);
  assert.equal(attempts, 1);
  assert.equal(await editor.uploadPhoto(photoFile, metadata), true);
  assert.equal(editor.state.form.photos.length, 2);
  assert.deepEqual(calls, []);
  editor.dispose();
});

test('세션 종료·편집권 만료 후 늦은 성공 응답은 폼에 반영하지 않음', async () => {
  for (const end of ['dispose', 'expire']) {
    let finish;
    let signal;
    const { editor, timers, calls } = setup({
      uploadPhoto: (...args) => {
        signal = args.at(-1);
        return new Promise((resolve) => {
          finish = resolve;
        });
      },
    });
    await editor.open();
    const pending = editor.uploadPhoto(photoFile, metadata);
    if (end === 'dispose') editor.dispose();
    else [...timers.values()].find((timer) => timer.delay === 300_000).fn();
    assert.equal(signal.aborted, true);
    finish(uploaded);
    assert.equal(await pending, false);
    assert.equal(editor.state.form.photos.length, 1);
    assert.equal(editor.state.dirty, false);
    assert.equal(await editor.uploadPhoto(photoFile, metadata), false);
    if (end === 'expire') {
      assert.equal(editor.state.blocked, true);
      assert.match(editor.state.errors[0], /만료/);
    }
    editor.dispose();
    assert.deepEqual(calls, [['release', '1', 'test-token']]);
  }
});

test('401·편집권 상실은 미저장 입력을 유지하고 추가 업로드와 저장을 막음', async () => {
  for (const error of [failure(401, 'SESSION_EXPIRED'), failure(409, 'EDIT_LOCK_NOT_OWNED')]) {
    let attempts = 0;
    const { editor } = setup({
      uploadPhoto: async () => {
        attempts++;
        throw error;
      },
    });
    await editor.open();
    editor.change((form) => ({ ...form, tagline: '유지' }));
    assert.equal(await editor.uploadPhoto(photoFile, metadata), false);
    assert.equal(editor.state.blocked, true);
    assert.equal(editor.state.form.tagline, '유지');
    assert.equal(await editor.uploadPhoto(photoFile, metadata), false);
    assert.equal(await editor.save(), false);
    assert.equal(attempts, 1);
    editor.dispose();
  }
});

test('다른 도시·중복 자산·잘못된 응답은 추가하지 않고 순서 한계는 등록 전에 안내함', async () => {
  let attempts = 0;
  const replies = [{ ...uploaded, cityId: '2' }, { ...uploaded, id: '5' }, null];
  const { editor } = setup({ uploadPhoto: async () => replies[attempts++] });
  await editor.open();
  for (const reply of replies) {
    assert.equal(await editor.uploadPhoto(photoFile, metadata), false, JSON.stringify(reply));
    assert.equal(editor.state.form.photos.length, 1);
    assert.equal(editor.state.dirty, false);
    assert.equal(editor.state.errors.length, 1);
  }
  editor.change((form) => ({ ...form, photos: [{ ...form.photos[0], displayOrder: 2147483647 }] }));
  assert.equal(await editor.uploadPhoto(photoFile, metadata), false);
  assert.equal(attempts, 3);
  editor.dispose();
});

test('전체 저장 변환은 사진·출처·큰 문자열 ID를 유지하며 검토를 자동 확인하지 않음', () => {
  const original = fixture();
  const form = draftToForm(original);
  form.tagline = '변경';
  const write = draftToWrite(form);
  assert.deepEqual(write.photos, [
    { photoAssetId: '5', displayOrder: 1, altText: '풍경', caption: null },
  ]);
  assert.equal(write.contentItems[0].id, '9007199254740993');
  assert.deepEqual(write.contentItems[0].sources, [
    { sourceDocumentId: '3', evidenceNote: '원문 근거', reviewAction: 'KEEP' },
  ]);
  assert.equal(write.safetyDraft, null);
  assert.equal(original.tagline, '산책하기 좋은 도시');
  form.nameEn = '  ';
  assert.equal(draftToWrite(form).nameEn, null);
});
test('기존 안전 초안도 버전 메타데이터를 제외한 쓰기 형식으로 유지함', () => {
  const draft = fixture();
  draft.safetyDraft = { revisionId: '8', reviewState: 'UNVERIFIED', items: [] };
  assert.deepEqual(draftToWrite(draftToForm(draft)).safetyDraft, {
    reviewState: 'UNVERIFIED',
    items: [],
  });
});
test('안전 재검토 저장은 확인한 공개 버전을 지정하며 다른 탭의 미저장 내용을 보존함', async () => {
  const safety = { reviewState: 'UNVERIFIED', items: [] };
  const { editor } = setup({
    reviewDraftSafety: async (id, token, body) => {
      assert.equal(token, 'test-token');
      assert.deepEqual(body, {
        expectedRevisionId: '9',
        expectedEditVersion: '1',
        reviewedPublicSafetyRevisionId: '11',
        safety,
      });
      return {
        data: { ...fixture(), safetyDraft: safety, baseSafetyRevisionId: '11', editVersion: '2' },
        etag: '"draft-9-2"',
      };
    },
  });
  await editor.open();
  editor.change((form) => ({ ...form, tagline: '보존할 일반 초안' }));
  assert.equal(await editor.reviewSafety('11', safety), true);
  assert.equal(editor.state.form.tagline, '보존할 일반 초안');
  assert.equal(editor.state.dirty, true);
  assert.equal(editor.state.form.editVersion, '2');
  editor.dispose();
});
test('안전 출처 편집은 검토자와 시각을 전송하지 않으며 상충 문안의 서로 다른 원문을 요구함', () => {
  const doc = { id: '3', url: 'https://example.com/warning', publisherType: 'GOVERNMENT' };
  const source = {
    sourceDocument: doc,
    checkedBy: { id: '1' },
    checkedAt: '2026-01-01T00:00:00Z',
    evidenceNote: '근거',
    evidenceExcerpt: '인용',
  };
  const item = {
    title: '검토',
    body: '내용',
    kind: 'LOCAL_CAUTION',
    scopeType: 'CITY',
    cityCoverage: 'WHOLE_CITY',
    originalScopeText: '지역',
    cityScopeNote: '도시 전체',
    displayOrder: 1,
    reliabilityStatus: 'CONFLICT',
    conflictSummary: '차이',
    sources: [source],
  };
  const form = { reviewState: 'PARTIAL', items: [item] };
  assert.match(safetyPublicationIssue(form), /두 곳/);
  item.sources.push({
    ...source,
    sourceDocument: { ...doc, id: '4', url: 'https://example.com/update' },
  });
  assert.equal(safetyPublicationIssue(form), null);
  assert.deepEqual(safetyToWrite(form).items[0].sources[0], {
    sourceDocumentId: '3',
    evidenceNote: '근거',
    evidenceExcerpt: '인용',
    reviewAction: 'KEEP',
  });
});
test('미분류 상태로 이미 게시한 공식 문안은 기존 근거와 확인일을 유지해 재확인 중으로 보낼 수 있음', () => {
  const form = {
    reviewState: 'CHECKED',
    items: [
      {
        kind: 'OFFICIAL_ADVISORY',
        reliabilityStatus: 'RECHECKING',
        displayOrder: 1,
        title: '안내',
        body: '기존 문안',
        scopeType: 'CITY',
        originalScopeText: '교토',
        cityCoverage: 'WHOLE_CITY',
        cityScopeNote: '시 전역',
        sources: [
          {
            sourceDocument: { publisherType: 'UNKNOWN' },
            evidenceNote: '기존 대조 기록',
            checkedAt: '2026-01-01T00:00:00Z',
            reviewAction: 'KEEP',
          },
        ],
      },
    ],
  };
  assert.equal(safetyPublicationIssue(form), null);
  form.items[0].sources[0].reviewAction = 'CONFIRM';
  assert.match(safetyPublicationIssue(form), /기존 원문 확인일/);
  form.items[0].reliabilityStatus = 'ACTIVE';
  assert.match(safetyPublicationIssue(form), /발령 기관/);
});
test('좌표 한쪽 누락·순서 중복·근거 없는 확인을 저장 전에 차단함', () => {
  const form = draftToForm(fixture());
  form.coordinates.latitude = '';
  assert.ok(validateDraftForm(form).length);
  form.coordinates.latitude = '35';
  form.contentItems.push({ ...structuredClone(form.contentItems[0]), id: '44' });
  assert.ok(validateDraftForm(form).some((error) => error.includes('노출 순서')));
  form.contentItems.pop();
  form.contentItems[0].sources[0].reviewAction = 'CONFIRM';
  form.contentItems[0].sources[0].evidenceNote = '';
  assert.ok(validateDraftForm(form).some((error) => error.includes('근거')));
});
test('초안 저장과 게시 전 검사에서 첫 오류의 탭과 입력 위치를 구분함', async () => {
  const { editor, calls } = setup();
  await editor.open();
  editor.change((form) => ({ ...form, coordinates: { latitude: '91', longitude: '' } }));
  assert.equal(await editor.save(), false);
  assert.equal(editor.state.invalidField, 'basic.latitude');
  editor.change((form) => ({ ...form, coordinates: { latitude: '0', longitude: '' } }));
  assert.equal(await editor.preparePublication(), false);
  assert.equal(editor.state.invalidField, 'basic.longitude');
  editor.change((form) => ({
    ...form,
    coordinates: { latitude: '0', longitude: '0' },
    photos: [...form.photos, { ...form.photos[0], asset: { id: '7' } }],
  }));
  assert.equal(await editor.save(), false);
  assert.equal(editor.state.invalidField, 'photos.1.displayOrder');
  editor.change((form) => ({
    ...form,
    photos: [],
    contentItems: form.contentItems.map((item) => ({
      ...item,
      sources: item.sources.map((source) => ({
        ...source,
        evidenceNote: '',
        reviewAction: 'CONFIRM',
      })),
    })),
  }));
  assert.equal(await editor.save(), false);
  assert.equal(editor.state.invalidField, 'content.0.evidenceNote.0');
  editor.change((form) => ({ ...form, contentItems: [] }));
  assert.equal(editor.state.invalidField, null);
  assert.equal(calls.length, 0);
  editor.dispose();
});
test('사진 출처 및 권리 오류마다 수정할 입력 이름을 지정함', () => {
  const info = {};
  assert.equal(rightsViolation(info).field, 'licenseName');
  info.sourceKind = 'CC_BY';
  assert.equal(rightsViolation(info).field, 'sourceUrl');
  info.sourceKind = 'SELF';
  assert.equal(rightsViolation(info).field, 'creatorName');
  info.creatorName = '저작자';
  assert.equal(rightsViolation(info).field, 'usageNote');
  info.usageNote = '직접 촬영';
  info.evidence = { size: 2, type: 'text/plain' };
  assert.equal(rightsViolation(info).field, 'evidence');
  info.evidence = null;
  assert.equal(rightsViolation(info).field, 'rightsConfirmed');
  info.rightsConfirmed = true;
  assert.equal(rightsViolation(info), null);
});
test('초안을 읽고 갱신된 ETag로 다음 저장을 수행하며 공개 API는 호출하지 않음', async () => {
  const { editor, calls } = setup();
  await editor.open();
  editor.change((form) => ({ ...form, tagline: '첫 수정' }));
  assert.equal(await editor.save(), true);
  editor.change((form) => ({ ...form, tagline: '다음 수정' }));
  await editor.save();
  assert.deepEqual(
    calls.filter(([op]) => op === 'save').map((call) => call[1]),
    ['"draft-9-1"', '"draft-9-2"'],
  );
  assert.equal(editor.state.dirty, false);
  assert.equal(await editor.close(), true);
  assert.equal(calls.at(-1)[0], 'release');
});
test('초안이 없다는 명시적 응답에만 초안을 생성함', async () => {
  let creates = 0;
  const { editor } = setup({
    draft: async () => {
      throw failure(404, 'DRAFT_NOT_FOUND');
    },
    createDraft: async () => {
      creates++;
      return { data: fixture(), etag: '"new"' };
    },
  });
  await editor.open();
  assert.equal(creates, 1);
  assert.equal(editor.state.phase, 'editing');
  editor.dispose();
  const other = setup({
    draft: async () => {
      throw failure(404, 'CITY_NOT_FOUND');
    },
    createDraft: async () => {
      creates++;
    },
  });
  await other.editor.open();
  assert.equal(creates, 1);
  assert.equal(other.editor.state.phase, 'error');
  other.editor.dispose();
});
test('다른 편집 창의 잠금을 자동 인수하지 않고 명시적인 재개 요청만 보냄', async () => {
  let acquired = 0;
  let resumed = 0;
  const { editor, lease } = setup({
    lock: async () => ({ isLocked: true, editorInstanceId: 'old-editor', owner: { id: '1' } }),
    acquireLock: async () => {
      acquired++;
    },
    resumeLock: async (id, old, next) => {
      resumed++;
      assert.equal(old, 'old-editor');
      assert.equal(next, 'new-editor');
      return lease;
    },
  });
  await editor.open();
  assert.equal(editor.state.phase, 'locked');
  assert.equal(acquired, 0);
  assert.equal(resumed, 0);
  await editor.open(true);
  assert.equal(resumed, 1);
  assert.equal(editor.state.phase, 'editing');
  editor.dispose();
});
for (const [status, code] of [
  [412, 'RESOURCE_VERSION_MISMATCH'],
  [503, 'NETWORK_ERROR'],
  [409, 'EDIT_LOCK_NOT_OWNED'],
]) {
  test(`${code} 때 입력을 유지하고 자동 재저장을 막음`, async () => {
    let saves = 0;
    const { editor } = setup({
      saveDraft: async () => {
        saves++;
        throw failure(status, code);
      },
    });
    await editor.open();
    editor.change((form) => ({ ...form, tagline: '남겨야 하는 입력' }));
    await editor.save();
    await editor.save();
    assert.equal(saves, 1);
    assert.equal(editor.state.form.tagline, '남겨야 하는 입력');
    assert.equal(editor.state.dirty, true);
    assert.ok(editor.state.blocked || editor.state.uncertain);
    editor.dispose();
  });
}
test('heartbeat는 사용자 활동을 보고하지 않으며 만료 시 입력을 보존하고 저장을 차단함', async () => {
  const { editor, timers } = setup();
  await editor.open();
  editor.change((form) => ({ ...form, tagline: '입력' }));
  assert.ok([...timers.values()].some((timer) => timer.delay === 60_000));
  await editor.heartbeat();
  [...timers.values()].find((timer) => timer.delay === 300_000).fn();
  assert.equal(editor.state.blocked, true);
  assert.equal(editor.state.form.tagline, '입력');
  assert.equal(await editor.save(), false);
  editor.dispose();
});
test('화면을 떠난 뒤 도착한 잠금 획득 응답도 반납함', async () => {
  let finish;
  const { editor, calls, lease } = setup({
    acquireLock: () =>
      new Promise((resolve) => {
        finish = resolve;
      }),
  });
  const opening = editor.open();
  await Promise.resolve();
  editor.dispose();
  finish(lease);
  await opening;
  assert.equal(calls.filter(([op]) => op === 'release').length, 1);
});

test('게시 전 확인은 미저장 입력을 먼저 저장하고 그 버전으로 검사하며 자동 게시하지 않음', async () => {
  const { editor, calls } = setup();
  await editor.open();
  editor.change((form) => ({ ...form, tagline: '새 소개' }));
  assert.equal(await editor.preparePublication(), true);
  assert.deepEqual(
    calls.map(([op]) => op),
    ['save', 'preview'],
  );
  assert.deepEqual(calls[1][1], { expectedRevisionId: '9', expectedEditVersion: '2' });
  assert.equal(editor.state.preview.draft.tagline, '새 소개');
  assert.equal(editor.state.dirty, false);
  editor.dispose();
});
test('저장 실패 시 미리보기와 게시를 요청하지 않음', async () => {
  const { editor, calls } = setup({
    saveDraft: async () => {
      throw failure(422, 'VALIDATION_FAILED');
    },
  });
  await editor.open();
  editor.change((form) => ({ ...form, tagline: '수정' }));
  assert.equal(await editor.preparePublication(), false);
  assert.equal(editor.state.dirty, true);
  assert.deepEqual(calls, []);
  editor.dispose();
});
test('미리보기 없이 게시하지 않고, 확인 뒤 수정하면 이전 미리보기를 폐기함', async () => {
  const { editor, calls } = setup();
  await editor.open();
  assert.equal(await editor.publish(), false);
  await editor.preparePublication();
  editor.change((form) => ({ ...form, tagline: '수정' }));
  assert.equal(editor.state.preview, null);
  assert.equal(await editor.publish(), false);
  assert.equal(
    calls.some(([op]) => op === 'publish'),
    false,
  );
  editor.dispose();
});
test('게시 조건 미충족은 화면에 남기고 게시 요청은 보내지 않음', async () => {
  const { editor, calls } = setup({
    previewDraft: async () => ({
      revisionId: '9',
      editVersion: '1',
      canPublish: false,
      violations: [{ path: '/contentItems/0/sources', code: 'SOURCE_UNCHECKED' }],
    }),
  });
  await editor.open();
  await editor.preparePublication();
  assert.equal(editor.state.preview.violations.length, 1);
  assert.equal(await editor.publish(), false);
  assert.equal(
    calls.some(([op]) => op === 'publish'),
    false,
  );
  editor.dispose();
});
test('게시 성공 후 타이머와 편집권을 정리하고 중복 게시·초안 생성을 차단함', async () => {
  const { editor, calls, timers } = setup();
  await editor.open();
  await editor.preparePublication();
  assert.equal(await editor.publish(), true);
  assert.equal(editor.state.phase, 'published');
  assert.equal(timers.size, 0);
  assert.equal(editor.lease, null);
  await editor.open();
  assert.equal(await editor.publish(), false);
  assert.equal(calls.filter(([op]) => op === 'publish').length, 1);
  await editor.close();
  assert.equal(
    calls.some(([op]) => op === 'release'),
    false,
  );
});
for (const [status, code] of [
  [409, 'DRAFT_VERSION_MISMATCH'],
  [409, 'SAFETY_CHANGED'],
  [422, 'PUBLICATION_NOT_READY'],
  [502, 'INVALID_RESPONSE'],
  [503, 'NETWORK_ERROR'],
]) {
  test(`게시 ${code} 응답 후 내용을 유지하고 확인 없이 재게시하지 않음`, async () => {
    let attempts = 0;
    const { editor, calls } = setup({
      publishDraft: async () => {
        attempts++;
        throw failure(status, code);
      },
    });
    await editor.open();
    await editor.preparePublication();
    assert.equal(await editor.publish(), false);
    assert.equal(editor.state.preview, null);
    assert.equal(editor.state.form.nameKo, '교토');
    assert.equal(await editor.publish(), false);
    assert.equal(attempts, 1);
    if (status >= 500) {
      assert.equal(editor.state.publicationUncertain, true);
      assert.deepEqual(editor.state.errors, []);
      assert.equal(editor.state.message, '게시 결과를 확인하지 못했어요.');
      await editor.open();
      assert.equal(await editor.preparePublication(), false);
      assert.deepEqual(
        calls.map(([op]) => op),
        ['preview'],
      );
    }
    editor.dispose();
  });
}
test('게시 응답 누락 후 늦은 편집권 오류에도 안내를 유지하고 목록 복귀 시 잠금을 반납함', async () => {
  let rejectHeartbeat;
  const { editor, timers, calls } = setup({
    publishDraft: async () => null,
    heartbeat: () =>
      new Promise((_, reject) => {
        rejectHeartbeat = reject;
      }),
  });
  await editor.open();
  await editor.preparePublication();
  const checking = editor.heartbeat();
  assert.equal(await editor.publish(), false);
  rejectHeartbeat(failure(409, 'EDIT_LOCK_NOT_OWNED'));
  await checking;
  assert.equal(timers.size, 0);
  assert.equal(editor.state.publicationUncertain, true);
  assert.deepEqual(editor.state.errors, []);
  assert.equal(editor.state.message, '게시 결과를 확인하지 못했어요.');
  assert.equal(await editor.close(), true);
  assert.equal(calls.at(-1)[0], 'release');
});
test('미리보기 후 편집권을 잃으면 게시하지 않음', async () => {
  const { editor, calls } = setup({
    heartbeat: async () => {
      throw failure(409, 'EDIT_LOCK_NOT_OWNED');
    },
  });
  await editor.open();
  await editor.preparePublication();
  await editor.heartbeat();
  assert.equal(await editor.publish(), false);
  assert.equal(
    calls.some(([op]) => op === 'publish'),
    false,
  );
  editor.dispose();
});
test('게시 처리 중 중복 클릭을 차단하고 늦은 잠금 오류보다 게시 성공 결과를 우선함', async () => {
  let finish;
  const { editor } = setup({
    publishDraft: () =>
      new Promise((resolve) => {
        finish = resolve;
      }),
    heartbeat: async () => {
      throw failure(409, 'EDIT_LOCK_NOT_OWNED');
    },
  });
  await editor.open();
  await editor.preparePublication();
  const publishing = editor.publish();
  assert.equal(await editor.publish(), false);
  await editor.heartbeat();
  finish({ id: '1', visibility: 'PUBLIC' });
  assert.equal(await publishing, true);
  assert.equal(editor.state.phase, 'published');
  assert.equal(editor.state.blocked, false);
  editor.dispose();
});
