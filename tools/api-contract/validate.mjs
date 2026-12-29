import { readFile, writeFile } from 'node:fs/promises';
import SwaggerParser from '@apidevtools/swagger-parser';
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';
import assert from 'node:assert/strict';

const specUrl = new URL('../../docs/backend/openapi-v1.json', import.meta.url);
const spec = JSON.parse(await readFile(specUrl, 'utf8'));
await SwaggerParser.validate(structuredClone(spec));
const ajv = new Ajv2020({ strict: false, allErrors: true });
addFormats(ajv);
ajv.addSchema({ $id: 'urn:tripee:contract', components: spec.components });
const validators = Object.fromEntries(
  Object.keys(spec.components.schemas).map((name) => [
    name,
    ajv.compile({ $ref: 'urn:tripee:contract#/components/schemas/' + name }),
  ]),
);
const results = [];
const check = (name, fn) => {
  try {
    fn();
    results.push({ name, ok: true });
  } catch (e) {
    results.push({ name, ok: false, message: e.message });
  }
};
const dataCheck = (name, schema, data, expected) =>
  check(name, () =>
    assert.equal(
      Boolean(validators[schema](data)),
      expected,
      JSON.stringify(validators[schema].errors),
    ),
  );
const clone = (x) => structuredClone(x);
const now = '2026-09-28T03:00:00Z';
const sourceWrite = { sourceDocumentId: '1', evidenceNote: null, reviewAction: 'KEEP' };
const content = {
  id: null,
  kind: 'EXPERIENCE',
  title: null,
  body: null,
  displayOrder: 1,
  isSelected: false,
  sources: [sourceWrite],
};
const blankDraft = {
  nameKo: null,
  nameEn: null,
  coordinates: null,
  tagline: null,
  tagIds: [],
  photos: [],
  contentItems: [],
  safetyDraft: null,
};
const readyDraft = {
  ...blankDraft,
  nameKo: '교토',
  nameEn: 'Kyoto',
  coordinates: { latitude: 35, longitude: 135 },
  tagline: '역사 여행',
  tagIds: ['1'],
  photos: [{ photoAssetId: '1', displayOrder: 1, altText: '교토 거리', caption: null }],
  contentItems: [
    {
      ...content,
      title: '시장 탐방',
      body: '자료로 확인한 경험',
      isSelected: true,
      sources: [
        {
          sourceDocumentId: '1',
          evidenceNote: '제공한 자료에서 확인한 내용',
          reviewAction: 'CONFIRM',
        },
      ],
    },
  ],
};
const country = { id: '1', code: 'JP', nameKo: '일본', nameEn: 'Japan' };
const preparing = {
  id: '1',
  country,
  nameKo: '교토',
  nameEn: 'Kyoto',
  coordinates: { latitude: 35, longitude: 135 },
  visibility: 'PREPARING',
  message: '도시 정보를 준비 중이에요.',
};
const publicSource = {
  sourceDocumentId: '1',
  url: 'https://example.com/source',
  title: '검증용 자료',
  publisher: null,
  checkedAt: now,
};
const publicContent = {
  id: '1',
  kind: 'EXPERIENCE',
  title: '시장 탐방',
  body: '예제 본문',
  displayOrder: 1,
  sources: [publicSource],
};
dataCheck(
  '공식 SNS 공개 근거',
  'PublicSafetySource',
  {
    ...publicSource,
    publisherType: 'GOVERNMENT',
    channel: 'SNS',
    sourcePublishedAt: null,
  },
  true,
);
for (const field of ['evidenceExcerpt', 'evidenceNote', 'checkedBy', 'exceptionReason']) {
  dataCheck(
    '공개 안전 근거에서 비공개 필드 거부 ' + field,
    'PublicSafetySource',
    {
      ...publicSource,
      [field]: '내부 근거',
    },
    false,
  );
}
const cityCheck = {
  sourceDocumentId: '1',
  title: '도시 안내',
  url: publicSource.url,
  outcome: 'DUE',
  checkedAt: now,
  countryCode: null,
  cityId: '1',
  cityName: '교토',
};
for (const outcome of ['FAILED', 'CHANGED', 'DUE']) {
  dataCheck(
    '관리자 안전정보 목록 ' + outcome,
    'SafetySourceChecks',
    {
      items: [
        { ...cityCheck, outcome },
        {
          ...cityCheck,
          title: '전국 공지',
          outcome,
          countryCode: 'JP',
          cityId: null,
          cityName: null,
        },
      ],
    },
    true,
  );
}
for (const cityName of [undefined, null, '', 1]) {
  dataCheck(
    '도시 점검 이름 오류 ' + String(cityName),
    'SafetySourceChecks',
    { items: [{ ...cityCheck, cityName }] },
    false,
  );
}
dataCheck(
  '도시 점검 이름 미등록 표시',
  'SafetySourceChecks',
  { items: [{ ...cityCheck, cityName: '이름 미등록' }] },
  true,
);
dataCheck(
  '국가 점검에 도시명 거부',
  'SafetySourceChecks',
  { items: [{ ...cityCheck, cityId: null, countryCode: 'JP' }] },
  false,
);
const publicCity = {
  id: '1',
  country,
  nameKo: '교토',
  nameEn: 'Kyoto',
  coordinates: { latitude: 35, longitude: 135 },
  visibility: 'PUBLIC',
  revisionId: '101',
  tagline: '역사 여행',
  tags: [],
  photos: [
    {
      assetId: '1',
      imageUrl: '/api/v1/media/photo-assets/1',
      largeImageUrl: '/api/v1/media/photo-assets/1/large',
      focusX: 0,
      focusY: 100,
      displayOrder: 1,
      altText: '예제 사진',
      caption: null,
      workTitle: null,
      sourceUrl: 'https://example.com/photo',
      creatorName: null,
      licenseName: '예제',
      licenseUrl: null,
    },
  ],
  experiences: [publicContent],
  visitPeriods: [{ ...publicContent, kind: 'VISIT_PERIOD' }],
  arrival: [{ ...publicContent, kind: 'ARRIVAL' }],
  localTransport: [{ ...publicContent, kind: 'LOCAL_TRANSPORT' }],
  considerations: [],
  safety: { revisionId: '201', reviewState: 'UNVERIFIED', items: [], publishedAt: now },
  publishedAt: now,
};
const safety = {
  kind: 'OFFICIAL_ADVISORY',
  assessment: 'ISSUED',
  officialLevel: 'LEVEL_1',
  scopeType: 'CITY',
  originalScopeText: '예제 적용 범위',
  cityCoverage: 'WHOLE_CITY',
  cityScopeNote: '도시 전역',
  title: '예제 경보',
  body: '실제 경보가 아닌 테스트',
  displayOrder: 1,
  effectiveFrom: null,
  effectiveUntil: null,
  sources: [sourceWrite],
};

dataCheck('미완성 초안 허용', 'DraftWrite', blankDraft, true);
dataCheck('편집 가능한 초안 예제', 'DraftWrite', readyDraft, true);
const photoLink = readyDraft.photos[0];
for (const focus of [
  { focusX: 0, focusY: 100 },
  { focusX: 100, focusY: 0 },
]) {
  dataCheck(
    '사진 초점 경계 ' + JSON.stringify(focus),
    'PhotoLinkWrite',
    { ...photoLink, ...focus },
    true,
  );
}
for (const focus of [
  { focusX: 20 },
  { focusY: 20 },
  { focusX: -1, focusY: 50 },
  { focusX: 50, focusY: 101 },
  { focusX: 50.5, focusY: 50 },
  { focusX: null, focusY: null },
  { focusX: '50', focusY: 50 },
  { blockedAt: null },
]) {
  dataCheck(
    '초안 사진 입력 거부 ' + JSON.stringify(focus),
    'PhotoLinkWrite',
    { ...photoLink, ...focus },
    false,
  );
}
const selfRights = {
  sourceKind: 'SELF',
  creatorName: '촬영자',
  sourceUrl: null,
  licenseName: null,
  licenseUrl: null,
  usageNote: '촬영자 원본 보유 확인',
};
const selfMetadata = { ...selfRights, rightsConfirmed: true };
const cc0 = {
  sourceKind: 'CC0',
  workTitle: null,
  sourceUrl: 'https://example.org/photo',
  creatorName: null,
  licenseName: 'CC0 1.0',
  licenseUrl: 'https://creativecommons.org/publicdomain/zero/1.0/',
  usageNote: null,
  rightsConfirmed: true,
};
const ccBy = {
  ...cc0,
  sourceKind: 'CC_BY',
  creatorName: '저작자',
  workTitle: '교토 거리',
  licenseName: 'CC BY 2.5',
  licenseUrl: 'https://creativecommons.org/licenses/by/2.5/',
};
dataCheck('직접 촬영 작품명 생략', 'PhotoMetadataWrite', selfMetadata, true);
dataCheck('CC0 촬영자 미표기', 'PhotoMetadataWrite', cc0, true);
for (const version of ['1.0', '2.0', '2.5', '3.0', '4.0']) {
  dataCheck(
    'CC BY ' + version,
    'PhotoMetadataWrite',
    {
      ...ccBy,
      licenseName: 'CC BY ' + version,
      licenseUrl: `https://creativecommons.org/licenses/by/${version}/`,
    },
    true,
  );
}
const legacyMetadata = clone(cc0);
delete legacyMetadata.sourceKind;
delete legacyMetadata.workTitle;
for (const [label, metadata] of [
  ['구형 6필드', legacyMetadata],
  ['권리 미확인', { ...cc0, rightsConfirmed: false }],
  ['검토 시각 주입', { ...cc0, rightsCheckedAt: now }],
  ['직접 촬영 근거 누락', { ...selfMetadata, usageNote: null }],
  ['직접 촬영자 누락', { ...selfMetadata, creatorName: null }],
  ['직접 촬영 외부 출처', { ...selfMetadata, sourceUrl: cc0.sourceUrl }],
  ['직접 촬영 라이선스', { ...selfMetadata, licenseUrl: cc0.licenseUrl }],
  ['CC0 원문 누락', { ...cc0, sourceUrl: null }],
  ['원문 URL 자격 정보', { ...cc0, sourceUrl: 'https://user@example.org/photo' }],
  ['CC0 비공식 URL', { ...cc0, licenseUrl: 'https://example.org/cc0/' }],
  ['CC BY 저작자 누락', { ...ccBy, creatorName: null }],
  ['CC BY 버전 불일치', { ...ccBy, licenseUrl: 'https://creativecommons.org/licenses/by/4.0/' }],
  ['CC BY 마지막 슬래시 누락', { ...ccBy, licenseUrl: ccBy.licenseUrl.slice(0, -1) }],
  ['미허용 조건', { ...ccBy, licenseName: 'CC BY-SA 2.5' }],
  ['작품명 길이 초과', { ...ccBy, workTitle: '가'.repeat(501) }],
]) {
  dataCheck('사진 권리 입력 거부 ' + label, 'PhotoMetadataWrite', metadata, false);
}
const publicPhoto = publicCity.photos[0];
const draftAsset = {
  id: '1',
  cityId: '1',
  imageUrl: publicPhoto.imageUrl,
  workTitle: null,
  sourceUrl: null,
  creatorName: selfRights.creatorName,
  licenseName: null,
  licenseUrl: null,
  usageNote: selfRights.usageNote,
  rightsCheckedAt: now,
  blockedAt: now,
};
const draftPhoto = {
  asset: draftAsset,
  displayOrder: 1,
  altText: null,
  caption: null,
  focusX: 50,
  focusY: 50,
};
const managedPhoto = {
  ...draftAsset,
  largeImageUrl: publicPhoto.largeImageUrl,
  sourceKind: 'SELF',
  rightsVersion: '2',
  publiclyVisible: false,
  hasOriginal: true,
  duplicate: false,
};
dataCheck('재검수 뒤 차단 유지', 'PhotoAssetList', { items: [managedPhoto] }, true);
const visiblePhoto = { ...managedPhoto, blockedAt: null, publiclyVisible: true };
dataCheck('공개본에서 차단 해제한 사진', 'PhotoAsset', visiblePhoto, true);
dataCheck(
  '차단한 사진의 공개 표시 거부',
  'PhotoAsset',
  { ...managedPhoto, publiclyVisible: true },
  false,
);
dataCheck(
  '미검수 사진의 공개 표시 거부',
  'PhotoAsset',
  { ...visiblePhoto, rightsCheckedAt: null },
  false,
);
dataCheck(
  '이관 사진 유형 미분류',
  'PhotoAsset',
  { ...managedPhoto, sourceKind: null, hasOriginal: false },
  true,
);
dataCheck('초안 사진 응답', 'DraftPhoto', draftPhoto, true);
dataCheck(
  '공개 직접 촬영 원문 없음',
  'PublicPhoto',
  { ...publicPhoto, sourceUrl: null, creatorName: '촬영자', licenseName: null },
  true,
);
for (const [schema, sample, fields] of [
  ['DraftPhoto', draftPhoto, ['focusX', 'focusY']],
  ['DraftPhotoAsset', draftAsset, ['blockedAt', 'workTitle']],
  ['PublicPhoto', publicPhoto, ['focusX', 'focusY', 'largeImageUrl', 'workTitle', 'sourceUrl']],
  [
    'PhotoAsset',
    managedPhoto,
    ['sourceKind', 'largeImageUrl', 'rightsVersion', 'publiclyVisible', 'hasOriginal', 'duplicate'],
  ],
]) {
  for (const field of fields) {
    const missing = clone(sample);
    delete missing[field];
    dataCheck(schema + ' 필수 응답 누락 ' + field, schema, missing, false);
  }
}
for (const field of ['originalKey', 'evidenceKey', 'usageNote', 'blockedAt', 'rightsVersion']) {
  dataCheck(
    '공개 사진 내부 정보 차단 ' + field,
    'PublicPhoto',
    { ...publicPhoto, [field]: 'private' },
    false,
  );
}
for (const [schema, photo] of [
  ['PublicPhoto', publicPhoto],
  ['DraftPhoto', draftPhoto],
]) {
  dataCheck(schema + ' 응답 초점 범위 검사', schema, { ...photo, focusX: 101 }, false);
  dataCheck(schema + ' 응답 초점 정수 검사', schema, { ...photo, focusY: 0.1 }, false);
}
for (const rightsVersion of [1, '0', '-1', '01']) {
  dataCheck(
    '권리 버전 거부 ' + JSON.stringify(rightsVersion),
    'PhotoAsset',
    { ...managedPhoto, rightsVersion },
    false,
  );
}
const evidence = {
  id: '3',
  checkedBy: '1',
  checkedAt: now,
  rightsSnapshot: { ...selfRights, workTitle: null, processingNote: '크기 조정' },
  hasFile: false,
  lastPublicEndAt: null,
  retentionHold: true,
};
dataCheck('파일 없는 증빙 보존', 'PhotoEvidenceList', { items: [evidence] }, true);
dataCheck('증빙 키 노출 거부', 'PhotoEvidence', { ...evidence, evidenceKey: 'private' }, false);
dataCheck(
  '검수 내역 원본 경로 거부',
  'PhotoEvidence',
  {
    ...evidence,
    rightsSnapshot: { ...evidence.rightsSnapshot, originalKey: 'private' },
  },
  false,
);
dataCheck('증빙 폐기 보류 해제', 'PhotoEvidenceHold', { retentionHold: false }, true);
dataCheck('증빙 폐기 보류 누락', 'PhotoEvidenceHold', {}, false);
dataCheck('저작자명 단독 정정', 'PhotoCorrection', { creatorName: '촬영자' }, true);
dataCheck('저작자명 삭제 거부', 'PhotoCorrection', { creatorName: null }, false);
dataCheck(
  '정정으로 원문 교체 거부',
  'PhotoCorrection',
  { creatorName: '촬영자', sourceUrl: cc0.sourceUrl },
  false,
);
const catalog = JSON.parse(
  await readFile(
    new URL('../../frontend/public/illustrations/catalog.json', import.meta.url),
    'utf8',
  ),
);
check('삽화 목록과 저장 계약 일치', () => {
  const codes = catalog.map(({ code }) => code);
  assert.deepEqual(spec.components.schemas.IllustrationCode.enum, codes);
  assert.equal(new Set(codes).size, codes.length);
  for (const code of codes) assert.match(code, /^[A-Z][A-Z0-9_]{0,29}$/);
});
dataCheck(
  '여러 경험에서 같은 삽화 선택',
  'DraftWrite',
  {
    ...blankDraft,
    contentItems: [1, 2].map((displayOrder) => ({
      ...content,
      displayOrder,
      illustrationCode: 'MARKET',
    })),
  },
  true,
);
for (const [schema, item] of [
  ['ContentWrite', content],
  ['ContentItem', { ...content, id: '1', sources: [] }],
  ['PublicContent', publicContent],
]) {
  for (const illustrationCode of ['MARKET', null]) {
    dataCheck(`${schema} 삽화 ${illustrationCode}`, schema, { ...item, illustrationCode }, true);
    dataCheck(
      `${schema} 경험 외 삽화 필드 거부 ${illustrationCode}`,
      schema,
      { ...item, kind: 'ARRIVAL', illustrationCode },
      false,
    );
  }
}
for (const illustrationCode of ['UNKNOWN_CODE', 'market', '', 1]) {
  dataCheck(
    `등록되지 않은 삽화 거부 ${illustrationCode}`,
    'ContentWrite',
    { ...content, illustrationCode },
    false,
  );
}
let d = clone(blankDraft);
delete d.photos;
dataCheck('전체 저장 배열 누락 차단', 'DraftWrite', d, false);
d = clone(blankDraft);
d.tagIds = ['1', '1'];
dataCheck('중복 태그 차단', 'DraftWrite', d, false);
d = clone(blankDraft);
d.tagline = ' ';
dataCheck('공백 소개 거부', 'DraftWrite', d, false);
d = clone(blankDraft);
d.publishedAt = now;
dataCheck('클라이언트 게시시각 주입 거부', 'DraftWrite', d, false);
d = clone(blankDraft);
d.coordinates = { latitude: 91, longitude: 135 };
dataCheck('잘못된 위도 거부', 'DraftWrite', d, false);
d = clone(blankDraft);
d.coordinates = { latitude: 35 };
dataCheck('좌표 쌍 필요', 'DraftWrite', d, false);
dataCheck('본문 3000자 허용', 'ContentWrite', { ...content, body: '가'.repeat(3000) }, true);
dataCheck('본문 3001자 거부', 'ContentWrite', { ...content, body: '가'.repeat(3001) }, false);
dataCheck(
  '저장 후보는 3개 초과 가능',
  'DraftWrite',
  {
    ...blankDraft,
    contentItems: [1, 2, 3, 4].map((displayOrder) => ({ ...content, displayOrder })),
  },
  true,
);
dataCheck('순서 0 거부', 'ContentWrite', { ...content, displayOrder: 0 }, false);
dataCheck(
  '출처 재확인 명시',
  'SourceLinkWrite',
  { ...sourceWrite, reviewAction: 'CONFIRM', evidenceNote: '확인 메모' },
  true,
);
dataCheck('출처 확인시각 주입 차단', 'SourceLinkWrite', { ...sourceWrite, checkedAt: now }, false);
dataCheck('관리자 지정 주입 차단', 'SourceLinkWrite', { ...sourceWrite, checkedBy: '1' }, false);
dataCheck('문자열 ID 유지', 'Id', '9007199254740993', true);
dataCheck('숫자 ID 전송 차단', 'Id', 9007199254740992, false);
dataCheck('음수 ID 차단', 'Id', '-1', false);
dataCheck('선행 0 ID 차단', 'Id', '01', false);
const cityInput = {
  countryId: '1',
  nameKo: '교토',
  nameEn: null,
  coordinates: null,
  tagline: null,
};
const confirmed = { ...cityInput, confirmedCityIds: ['9007199254740993', '2'] };
const adminCity = {
  id: '2',
  country,
  visibility: 'HIDDEN',
  nameKo: cityInput.nameKo,
  nameEn: null,
  draftNameKo: cityInput.nameKo,
  draftNameEn: null,
  coordinates: null,
  publishedRevisionId: null,
  draftRevisionId: '3',
  draftEditVersion: '0',
  publishedSafetyRevisionId: null,
};
for (const [schema, wrap] of [
  ['CityAdmin', (city) => city],
  ['AdminCityPage', (city) => ({ items: [city], nextCursor: null })],
  ['CityCreated', (city) => ({ city, draftRevisionId: city.draftRevisionId })],
]) {
  for (const [label, coordinates, valid] of [
    ['좌표 없음', null, true],
    ['좌표 있음', readyDraft.coordinates, true],
    ['좌표 키 누락', undefined, false],
    ['불완전한 좌표', { latitude: 0 }, false],
    ['위도 범위 초과', { latitude: 91, longitude: 0 }, false],
  ]) {
    dataCheck(schema + ' ' + label, schema, wrap({ ...adminCity, coordinates }), valid);
  }
}
const renamedCity = {
  ...adminCity,
  publishedRevisionId: '1',
  nameEn: 'Kyoto',
  draftNameKo: '교토시',
  draftNameEn: 'Kyoto City',
  coordinates: readyDraft.coordinates,
};
dataCheck('게시명과 초안명이 다른 도시', 'CityAdmin', renamedCity, true);
for (const key of ['draftNameKo', 'draftNameEn']) {
  dataCheck('초안명 키 누락 ' + key, 'CityAdmin', { ...adminCity, [key]: undefined }, false);
  dataCheck('초안명 공백 ' + key, 'CityAdmin', { ...adminCity, [key]: ' ' }, false);
  dataCheck('공개 상세 초안명 차단 ' + key, 'CityDetail', { ...preparing, [key]: null }, false);
}
for (const schema of ['CityCreate', 'CityDuplicateQuery']) {
  dataCheck(schema + ' 기존 다섯 필드 허용', schema, cityInput, true);
  for (const key of Object.keys(cityInput)) {
    const incomplete = { ...cityInput };
    delete incomplete[key];
    dataCheck(schema + ' 필드 누락 거부 ' + key, schema, incomplete, false);
  }
  dataCheck(
    schema + ' 좌표 한쪽 누락 거부',
    schema,
    { ...cityInput, coordinates: { latitude: 0 } },
    false,
  );
}
dataCheck('생성 시 확인한 후보 ID 전달', 'CityCreate', confirmed, true);
dataCheck('생성 시 빈 확인 목록 허용', 'CityCreate', { ...cityInput, confirmedCityIds: [] }, true);
dataCheck('중복 조회에는 확인 ID 거부', 'CityDuplicateQuery', confirmed, false);
for (const confirmedCityIds of [null, '1', [1], ['01'], [null], ['2', '2']]) {
  dataCheck(
    '잘못된 확인 ID 거부 ' + JSON.stringify(confirmedCityIds),
    'CityCreate',
    { ...cityInput, confirmedCityIds },
    false,
  );
}
const candidate = {
  id: '9007199254740993',
  nameKo: '교토',
  nameEn: null,
  visibility: 'HIDDEN',
  coordinates: null,
  nameMatch: true,
  coordinateMatch: false,
};
dataCheck('중복 후보 없음', 'CityDuplicateList', { items: [] }, true);
dataCheck(
  '좌표 없이 좌표가 일치하는 후보 거부',
  'CityDuplicateList',
  { items: [{ ...candidate, coordinateMatch: true }] },
  false,
);
dataCheck(
  '두 이름 없이 이름이 일치하는 후보 거부',
  'CityDuplicateList',
  { items: [{ ...candidate, nameKo: null }] },
  false,
);
dataCheck(
  '두 조건 모두 불일치하는 후보 거부',
  'CityDuplicateList',
  { items: [{ ...candidate, nameMatch: false }] },
  false,
);
dataCheck(
  '이름과 좌표가 모두 일치하는 후보',
  'CityDuplicateList',
  { items: [{ ...candidate, coordinates: readyDraft.coordinates, coordinateMatch: true }] },
  true,
);
dataCheck(
  '이름 일치와 좌표 일치 후보의 nullable 필드',
  'CityDuplicateList',
  {
    items: [
      candidate,
      {
        ...candidate,
        id: '2',
        nameKo: null,
        coordinates: readyDraft.coordinates,
        nameMatch: false,
        coordinateMatch: true,
      },
    ],
  },
  true,
);
for (const key of Object.keys(candidate)) {
  const incomplete = { ...candidate };
  delete incomplete[key];
  dataCheck('후보 필드 누락 거부 ' + key, 'CityDuplicateList', { items: [incomplete] }, false);
}
for (const key of ['nameMatch', 'coordinateMatch']) {
  dataCheck(
    '후보 일치 여부의 문자열 거부 ' + key,
    'CityDuplicateList',
    { items: [{ ...candidate, [key]: 'false' }] },
    false,
  );
}
const cityConflict = {
  type: 'about:blank',
  title: 'Conflict',
  status: 409,
  detail: '같은 국가의 도시를 확인해 주세요.',
  instance: '/api/v1/admin/cities',
  code: 'CITY_CONFIRM_REQUIRED',
  traceId: 'test',
};
for (const code of ['CITY_DUPLICATE', 'CITY_COORDINATES_REQUIRED', 'CITY_CONFIRM_REQUIRED'])
  dataCheck('도시 생성 충돌 ' + code, 'CityCreateConflict', { ...cityConflict, code }, true);
dataCheck(
  '다른 충돌 코드 거부',
  'CityCreateConflict',
  { ...cityConflict, code: 'EDIT_LOCK_HELD' },
  false,
);
dataCheck(
  '도시 생성 충돌 상태 검사',
  'CityCreateConflict',
  { ...cityConflict, status: 422 },
  false,
);
dataCheck('준비 중 공개 DTO', 'CityDetail', preparing, true);
dataCheck('준비 중 초안 노출 차단', 'CityDetail', { ...preparing, draft: readyDraft }, false);
dataCheck('공개 도시 DTO', 'CityDetail', publicCity, true);
d = clone(publicCity);
d.experiences = [1, 2, 3, 4].map((i) => ({ ...publicContent, id: String(i) }));
dataCheck('공개 경험 4개 거부', 'CityDetail', d, false);
d = clone(publicCity);
d.photos = [];
dataCheck('전체 사진 차단 후 본문 공개 유지', 'CityDetail', d, true);
delete d.photos;
dataCheck('공개 사진 배열 누락 거부', 'CityDetail', d, false);
d = clone(publicCity);
d.photos[0].altText = null;
dataCheck('공개 대체 텍스트 필수', 'CityDetail', d, false);
d = clone(publicCity);
d.leaseToken = 'secret';
dataCheck('공개 응답 잠금토큰 차단', 'CityDetail', d, false);
dataCheck(
  '안전정보 소수 초 6자리 허용',
  'SafetyItemWrite',
  { ...safety, effectiveFrom: '2026-12-16T00:00:00.000001Z' },
  true,
);
for (const field of ['effectiveFrom', 'effectiveUntil']) {
  dataCheck(
    '안전정보 소수 초 7자리 거절 ' + field,
    'SafetyItemWrite',
    { ...safety, [field]: '2026-12-16T09:00:00.0000001+09:00' },
    false,
  );
}
dataCheck('안전 공식 발령 조합', 'SafetyItemWrite', safety, true);
dataCheck('안전 특별 단계 허용', 'SafetyItemWrite', { ...safety, officialLevel: 'SPECIAL' }, true);
dataCheck('발령 단계 누락 거부', 'SafetyItemWrite', { ...safety, officialLevel: null }, false);
dataCheck(
  '미발령 단계 혼합 거부',
  'SafetyItemWrite',
  { ...safety, assessment: 'NOT_ISSUED' },
  false,
);
dataCheck(
  '현지 주의 조합',
  'SafetyItemWrite',
  { ...safety, kind: 'LOCAL_CAUTION', assessment: 'CAUTION', officialLevel: null },
  true,
);
dataCheck(
  '안전 본문 3001자 거부',
  'SafetyItemWrite',
  { ...safety, body: '가'.repeat(3001) },
  false,
);
dataCheck(
  '독립 안전정보 빈 상태',
  'SafetyView',
  { revisionId: null, reviewState: 'UNVERIFIED', items: [], publishedAt: null, publishedBy: null },
  true,
);
dataCheck(
  '재검토 기반 버전 명시',
  'SafetyReviewRequest',
  {
    expectedRevisionId: '101',
    expectedEditVersion: '1',
    reviewedPublicSafetyRevisionId: '202',
    safety: { reviewState: 'PARTIAL', items: [safety] },
  },
  true,
);
dataCheck(
  '기반 없는 재검토 거부',
  'SafetyReviewRequest',
  {
    expectedRevisionId: '101',
    expectedEditVersion: '1',
    safety: { reviewState: 'PARTIAL', items: [safety] },
  },
  false,
);
dataCheck('빈 검색 결과 정상', 'SearchResponse', { items: [] }, true);
dataCheck(
  '태그 영문명 포함',
  'Tag',
  { id: '1', code: 'HISTORY', labelKo: '역사', labelEn: 'History', isActive: true },
  true,
);
dataCheck(
  '태그 영문명 누락 거부',
  'Tag',
  { id: '1', code: 'HISTORY', labelKo: '역사', isActive: true },
  false,
);
const safetyConflict = {
  type: 'about:blank',
  title: 'Conflict',
  status: 409,
  detail: '안전정보를 다시 검토해 주세요.',
  instance: '/api/v1/admin/cities/1/draft/publications',
  code: 'SAFETY_CHANGED',
  traceId: 'test',
};
dataCheck('안전 충돌 시 최신 버전 필수', 'Problem', safetyConflict, false);
for (const [currentSafetyRevisionId, valid] of [
  ['25', true],
  [null, true],
  [25, false],
  ['0', false],
]) {
  dataCheck(
    '안전 충돌 응답의 버전 ' + JSON.stringify(currentSafetyRevisionId),
    'Problem',
    { ...safetyConflict, context: { expectedSafetyRevisionId: null, currentSafetyRevisionId } },
    valid,
  );
}
const localTime = '2026-12-16T09:00:00+09:00';
dataCheck(
  '안전정보 입력의 시간대 허용',
  'SafetyItemWrite',
  { ...safety, effectiveFrom: localTime },
  true,
);
dataCheck(
  '안전정보 응답의 UTC 형식 강제',
  'SafetyView',
  {
    revisionId: '25',
    reviewState: 'UNVERIFIED',
    items: [],
    publishedAt: localTime,
    publishedBy: null,
  },
  false,
);
dataCheck(
  '준비 중 도시 표시 조건 충돌',
  'Problem',
  {
    type: 'about:blank',
    title: 'Conflict',
    status: 409,
    detail: '준비 중인 도시의 이름과 좌표가 필요합니다.',
    instance: '/api/v1/admin/cities/1/draft',
    code: 'PREPARING_REQUIRES_REVISION',
    traceId: 'test',
  },
  true,
);
for (const path of [
  '',
  '/safetyDraft/items/1/sources/0/sourceDocumentId',
  '/safety/items/1/sources/0/sourceDocumentId',
  '/items/1/sources/0/sourceDocumentId',
  '/contentItems/0/body',
  '/metadata/usageNote',
  '/escaped~1key~0',
]) {
  dataCheck(
    `필드 오류 JSON Pointer 허용: ${path || '(root)'}`,
    'Violation',
    { path, code: 'INVALID_VALUE', message: '입력을 확인해 주세요.' },
    true,
  );
}
for (const path of ['contentItems/0/body', '/invalid~2escape']) {
  dataCheck(
    `필드 오류 JSON Pointer 거부: ${path}`,
    'Violation',
    { path, code: 'INVALID_VALUE', message: '입력을 확인해 주세요.' },
    false,
  );
}
dataCheck(
  '422 필드 오류 응답',
  'Problem',
  {
    type: 'about:blank',
    title: 'Unprocessable Entity',
    status: 422,
    detail: '초안 입력을 확인해 주세요.',
    instance: '/api/v1/admin/cities/1/draft',
    code: 'VALIDATION_FAILED',
    traceId: 'test',
    violations: [
      { path: '/contentItems/0/body', code: 'INVALID_VALUE', message: '본문을 확인해 주세요.' },
    ],
  },
  true,
);
dataCheck(
  'AI 자료 포함 요청',
  'AiSuggestionRequest',
  {
    expectedRevisionId: '101',
    expectedEditVersion: '0',
    sources: [{ sourceDocumentId: '1', text: '입력 자료' }],
  },
  true,
);
dataCheck(
  'AI 자료 없음 거부',
  'AiSuggestionRequest',
  { expectedRevisionId: '101', expectedEditVersion: '0', sources: [] },
  false,
);
dataCheck(
  'AI 출처 6개 거부',
  'AiSuggestionRequest',
  {
    expectedRevisionId: '101',
    expectedEditVersion: '0',
    sources: Array.from({ length: 6 }, () => ({ sourceDocumentId: '1', text: '본문' })),
  },
  false,
);
dataCheck(
  'AI 결과 자동저장 금지 계약',
  'AiSuggestionResponse',
  {
    basedOnRevisionId: '101',
    basedOnEditVersion: '0',
    persisted: true,
    experiences: [],
    warnings: [],
  },
  false,
);

const operations = [];
for (const [path, methods] of Object.entries(spec.paths))
  for (const [method, operation] of Object.entries(methods)) {
    operations.push({ path, method, operation });
    const headers = operation.parameters?.filter((p) => p.in === 'header').map((p) => p.name) ?? [];
    if (
      path.startsWith('/admin/') &&
      !(path === '/admin/csrf' || (path === '/admin/session' && method === 'post'))
    )
      check(`${method} ${path} 관리자 인증`, () =>
        assert.ok(operation.security.some((s) => s.AdminSession)),
      );
    if (path.startsWith('/admin/') && !['get', 'head'].includes(method))
      check(`${method} ${path} CSRF 헤더`, () => assert.ok(headers.includes('X-CSRF-TOKEN')));
    for (const name of [...path.matchAll(/\{([^}]+)\}/g)].map((m) => m[1]))
      check(`${method} ${path} 경로 매개변수 ${name}`, () =>
        assert.ok(
          operation.parameters.some((p) => p.in === 'path' && p.name === name && p.required),
        ),
      );
  }
check('operationId 중복 없음', () =>
  assert.equal(new Set(operations.map((x) => x.operation.operationId)).size, operations.length),
);
for (const [path, request, status, response] of [
  ['/admin/cities/duplicates', 'CityDuplicateQuery', 200, 'CityDuplicateList'],
  ['/admin/cities', 'CityCreate', 201, 'CityCreated'],
]) {
  check(path + ' 요청과 응답 계약, 편집권 불필요', () => {
    const op = spec.paths[path].post;
    assert.equal(
      op.requestBody.content['application/json'].schema.$ref,
      '#/components/schemas/' + request,
    );
    assert.equal(
      op.responses[status].content['application/json'].schema.$ref,
      '#/components/schemas/' + response,
    );
    assert.deepEqual(
      op.parameters.map((p) => p.name),
      ['X-CSRF-TOKEN'],
    );
    assert.equal(Boolean(op.responses[status].headers?.Location), status === 201);
  });
}
check('도시 생성 충돌 응답 계약', () => {
  const conflict = spec.paths['/admin/cities'].post.responses[409];
  assert.equal(
    conflict.content['application/problem+json'].schema.$ref,
    '#/components/schemas/CityCreateConflict',
  );
});
check('안전 독립 게시 잠금 예외', () =>
  assert.ok(
    !spec.paths['/admin/cities/{cityId}/safety'].put.parameters.some(
      (p) => p.name === 'X-Edit-Lock-Token',
    ),
  ),
);
check('안전 독립 게시 If-Match', () =>
  assert.ok(
    spec.paths['/admin/cities/{cityId}/safety'].put.parameters.some(
      (p) => p.name === 'If-Match' && p.required,
    ),
  ),
);
check('초안 조회 타인 잠금 차단 계약', () =>
  assert.ok(
    spec.paths['/admin/cities/{cityId}/draft'].get.parameters.some(
      (p) => p.name === 'X-Edit-Lock-Token' && p.required,
    ),
  ),
);
check('초안 전체 저장 조건부 요청', () =>
  assert.ok(
    spec.paths['/admin/cities/{cityId}/draft'].put.responses['412'] &&
      spec.paths['/admin/cities/{cityId}/draft'].put.responses['428'],
  ),
);
const audit = {
  id: '41',
  cityRefId: '1',
  revisionRefId: null,
  safetyRevisionRefId: null,
  actor: { id: '3', displayName: '관리자' },
  action: 'DELETE',
  occurredAt: now,
};
dataCheck('이력 도시명 포함', 'AuditSummary', { ...audit, cityName: '교토' }, true);
dataCheck('이력 도시명 미상', 'AuditSummary', { ...audit, cityName: null }, true);
dataCheck('이력 도시명 누락', 'AuditSummary', audit, false);
dataCheck('이력 도시명 공백', 'AuditSummary', { ...audit, cityName: ' ' }, false);
dataCheck(
  '이력 목록 스냅샷 제외',
  'AuditSummary',
  { ...audit, cityName: '교토', beforeData: {} },
  false,
);
const detail = { ...audit, snapshotSchemaVersion: 1, beforeData: {}, afterData: null };
dataCheck('이력 상세 도시명 포함', 'AuditDetail', { ...detail, cityName: 'Kyoto' }, true);
dataCheck('이력 상세 도시명 누락', 'AuditDetail', detail, false);
check('삭제 감사 조회 독립 경로', () => assert.ok(spec.paths['/admin/audit-events/{eventId}'].get));
check('도시 삭제 If-Match와 잠금', () =>
  assert.ok(
    ['If-Match', 'X-Edit-Lock-Token'].every((n) =>
      spec.paths['/admin/cities/{cityId}'].delete.parameters.some((p) => p.name === n),
    ),
  ),
);
const photoBase = '/admin/cities/{cityId}/photo-assets';
const photoPath = photoBase + '/{photoId}';
for (const [path, method, needsLock, needsVersion, output] of [
  [photoBase, 'get', true, false, 'PhotoAssetList'],
  [photoBase, 'post', true, false, 'PhotoAsset'],
  [photoBase + '/rights', 'get', false, false, 'PhotoAssetList'],
  [photoPath + '/block', 'post', false, false, 'PhotoAsset'],
  [photoPath + '/review', 'post', false, true, 'PhotoAsset'],
  [photoPath + '/correct', 'post', false, true, 'PhotoAsset'],
  [photoPath + '/release', 'post', false, true, 'PhotoAsset'],
  [photoPath + '/evidence', 'get', false, false, 'PhotoEvidenceList'],
  [photoPath + '/evidence/hold', 'put', false, false, 'PhotoEvidenceList'],
]) {
  check(`${method} ${path} 편집권·권리 버전·응답`, () => {
    const operation = spec.paths[path][method];
    const header = (name) => operation.parameters.find((p) => p.in === 'header' && p.name === name);
    assert.equal(header('X-Edit-Lock-Token')?.required, needsLock ? true : undefined);
    const version = header('If-Match');
    assert.equal(version?.required, needsVersion ? true : undefined);
    if (needsVersion) {
      const matches = ajv.compile(version.schema);
      assert.ok(matches('"12"'));
      for (const bad of ['12', '"0"', '*', 'W/"12"', '"1", "2"', '"draft-1"'])
        assert.ok(!matches(bad));
      for (const status of [409, 412, 428]) assert.ok(operation.responses[status]);
    }
    const status = path === photoBase && method === 'post' ? 201 : 200;
    assert.equal(
      operation.responses[status].content['application/json'].schema.$ref,
      '#/components/schemas/' + output,
    );
  });
}
for (const path of [photoBase, photoPath + '/review']) {
  check(path + ' 사진 파일과 선택 증빙', () => {
    const multipart = spec.paths[path].post.requestBody.content['multipart/form-data'];
    assert.equal(multipart.encoding.metadata.contentType, 'application/json');
    assert.equal(multipart.encoding.evidence.contentType, 'image/jpeg, image/png');
    const validate = ajv.compile({ ...multipart.schema, components: spec.components });
    const parts = path === photoBase ? { file: 'photo', metadata: ccBy } : { metadata: ccBy };
    assert.ok(validate(parts));
    assert.ok(validate({ ...parts, evidence: 'evidence' }));
    assert.ok(!validate({ ...parts, metadata: legacyMetadata }));
    assert.ok(!validate(path === photoBase ? { metadata: ccBy } : { ...parts, file: 'photo' }));
  });
}
for (const suffix of ['/original', '/evidence/{evidenceId}/file']) {
  check('관리자 전용 첨부 파일 ' + suffix, () => {
    const operation = spec.paths[photoPath + suffix].get;
    assert.ok(!operation.parameters.some((p) => p.name === 'X-Edit-Lock-Token'));
    assert.ok(operation.responses[200].content['application/octet-stream']);
    assert.ok(operation.responses[200].headers['Content-Disposition']);
    assert.ok(operation.responses[401] && operation.responses[404]);
  });
}
for (const suffix of ['', '/large']) {
  check('사진 공개 경로와 비공개 응답 ' + suffix, () => {
    const operation = spec.paths['/media/photo-assets/{assetId}' + suffix].get;
    assert.deepEqual(operation.security, []);
    assert.ok(operation.responses[200].content['image/jpeg']);
    assert.ok(operation.responses[200].content['image/png']);
    const cacheControl = ajv.compile(operation.responses[200].headers['Cache-Control'].schema);
    assert.ok(cacheControl('private, no-cache'));
    assert.ok(cacheControl('private, no-store'));
    assert.ok(!cacheControl('public, max-age=3600'));
    assert.ok(operation.responses[404]);
  });
}
check('GET에 요청 본문 없음', () =>
  assert.ok(operations.filter((o) => o.method === 'get').every((o) => !o.operation.requestBody)),
);
check('활동 시각 클라이언트 입력 거부', () => {
  const validate = ajv.compile(
    spec.paths['/admin/session/activity'].post.requestBody.content['application/json'].schema,
  );
  assert.equal(validate({ event: 'INPUT', occurredAt: now }), false);
});

check('Location 헤더는 생성 응답에만 명시됨', () => {
  for (const [path, operations] of Object.entries(spec.paths)) {
    for (const [method, operation] of Object.entries(operations)) {
      for (const [status, response] of Object.entries(operation.responses ?? {})) {
        if (response.headers?.Location) assert.equal(status, '201', `${method} ${path} ${status}`);
      }
    }
  }
});

const report = {
  openapi: '3.1.1',
  paths: Object.keys(spec.paths).length,
  operations: operations.length,
  schemas: Object.keys(validators).length,
  total: results.length,
  passed: results.filter((r) => r.ok).length,
  results,
};
await writeFile(new URL('./results.json', import.meta.url), JSON.stringify(report, null, 2) + '\n');
for (const r of results.filter((r) => !r.ok)) console.log(JSON.stringify(r));
console.log(
  JSON.stringify({
    paths: report.paths,
    operations: report.operations,
    schemas: report.schemas,
    total: report.total,
    passed: report.passed,
  }),
);
if (report.passed !== report.total) process.exitCode = 1;
