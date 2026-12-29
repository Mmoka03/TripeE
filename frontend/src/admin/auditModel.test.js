import test from 'node:test';
import assert from 'node:assert/strict';
import { actionName, auditChanges, auditTime, isCityNumber } from './auditModel.js';

test('도시 번호는 서버의 양의 bigint 문자열 범위만 허용한다', () => {
  assert.ok(isCityNumber('1'));
  assert.ok(isCityNumber('9223372036854775807'));
  for (const value of ['9223372036854775808', '01', '0', '-1', '1.2', '1e2', '', 'A', 1]) {
    assert.equal(isCityNumber(value), false);
  }
});

test('변경 시각은 한국 시간으로 표시하고 낯선 작업 코드는 표시하지 않는다', () => {
  assert.match(auditTime('2026-12-26T17:04:03.681820Z'), /27.*02:04:03/);
  assert.equal(actionName('DELETE'), '도시 삭제');
  assert.equal(actionName('constructor'), '기타 변경');
  assert.equal(auditTime('잘못된 시간'), null);
});

test('초안은 문안과 사진의 ID별로 실제 달라진 내용만 비교한다', () => {
  const item = { id: '1', kind: 'EXPERIENCE', title: '대나무 숲', body: '이전 문구' };
  const other = { ...item, id: '2' };
  const photo = { asset: { id: '4', usageNote: '비공개 근거' }, altText: '사진' };
  const rows = auditChanges({
    action: 'UPDATE_DRAFT',
    beforeData: { contentItems: [item, other], photos: [photo], editVersion: '4' },
    afterData: {
      contentItems: [other, { ...item, body: '새 문구' }],
      photos: [{ ...photo, altText: '숲길' }],
      editVersion: '5',
    },
  });
  assert.deepEqual(rows, [
    { label: '대표 경험 #1 · 본문', before: '이전 문구', after: '새 문구' },
    { label: '사진 #4 · 대체 텍스트', before: '사진', after: '숲길' },
  ]);
});

test('첫 초안의 평면 좌표와 폐기 전 기록의 중첩 좌표를 구분하며 0을 보존한다', () => {
  assert.deepEqual(auditChanges({ action: 'CREATE_DRAFT', afterData: { longitude: 0 } }), [
    { label: '경도', before: undefined, after: '0' },
  ]);
  assert.deepEqual(
    auditChanges({ action: 'DISCARD_DRAFT', beforeData: { coordinates: { latitude: 0 } } }),
    [{ label: '위도', before: '0', after: undefined }],
  );
});

test('게시 당시 안전정보를 선택하고 출처 주소·증빙·사진 파일 경로 등은 제외한다', () => {
  const rows = auditChanges({
    action: 'PUBLISH',
    afterData: {
      draft: {
        nameKo: '교토',
        contentItems: [
          {
            id: '1',
            kind: 'ARRIVAL',
            sources: [
              {
                sourceDocument: { id: '3', title: '공식 문서', url: 'private-url' },
                evidenceNote: 'private-note',
                evidenceExcerpt: 'private-excerpt',
              },
            ],
          },
        ],
        photos: [
          {
            asset: {
              id: '9',
              imageUrl: 'private-url',
              storageKey: 'private-key',
              usageNote: 'private-note',
            },
          },
        ],
        safetyDraft: { reviewState: 'UNVERIFIED' },
      },
      safety: { reviewState: 'CHECKED' },
      country: { nameKo: '일본' },
      tags: [{ labelKo: '산책' }],
    },
  });
  const shown = rows.map((row) => row.after);
  assert.ok(
    shown.includes('확인 완료') &&
      shown.includes('산책') &&
      shown.includes('공식 문서 #3 · 미확인'),
  );
  assert.doesNotMatch(JSON.stringify(rows), /private|안전정보[^}]+미확인/);
});

test('안전 항목 재생성으로 ID가 달라져도 같은 표시 순서에서 변경된 경보만 표시한다', () => {
  const item = { id: '10', kind: 'OFFICIAL_ADVISORY', displayOrder: 1, officialLevel: 'LEVEL_2' };
  const beforeData = { reviewState: 'CHECKED', items: [item] };
  assert.deepEqual(
    auditChanges({
      action: 'SAFETY_PUBLISH',
      beforeData,
      afterData: { ...beforeData, items: [{ ...item, id: '20', officialLevel: 'LEVEL_3' }] },
    }),
    [{ label: '안전정보 1번 · 공식 단계', before: '2단계', after: '3단계' }],
  );
});

test('공개 상태와 사진 차단·공개 여부를 한글로 표시한다', () => {
  assert.deepEqual(
    auditChanges({
      action: 'UNPUBLISH',
      beforeData: { visibility: 'PUBLIC' },
      afterData: { visibility: 'HIDDEN' },
    }),
    [{ label: '공개 상태', before: '공개', after: '비공개' }],
  );
  const beforeData = { photoId: '2', publiclyVisible: true, blockedAt: null };
  assert.deepEqual(
    auditChanges({
      action: 'PHOTO_BLOCK',
      beforeData,
      afterData: { ...beforeData, publiclyVisible: false, blockedAt: '2026-01-02T03:04:05Z' },
    }),
    [
      { label: '사진 #2 · 차단 상태', before: '차단 없음', after: '차단' },
      { label: '사진 #2 · 공개 여부', before: '공개', after: '비공개' },
    ],
  );
});

test('삭제 전 기록은 보관된 전체 행에서 당시 게시본과 초안의 도시명만 골라낸다', () => {
  const rows = auditChanges({
    action: 'DELETE',
    beforeData: {
      city: { published_revision_id: 2, draft_revision_id: 3, visibility: 'HIDDEN' },
      revisions: [
        { id: 1, name_ko: '과거' },
        { id: 2, name_ko: '게시 이름' },
        { id: 3, name_ko: '수정 이름' },
      ],
      photos: [{ storage_key: 'private' }],
      contentSources: [{ link: { evidence_note: 'private' } }],
    },
  });
  assert.deepEqual(
    rows.map((row) => row.before),
    ['비공개', '3', '1', '게시 이름', '수정 이름'],
  );
  assert.ok(rows.every((row) => row.after === undefined));
});
