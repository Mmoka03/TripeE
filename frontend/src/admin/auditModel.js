import { contentKinds } from './draftModel.js';
import { reliabilityStatuses, reviewStates, safetyLevels } from '../safetyLabels.js';

const actions = {
  CREATE_DRAFT: '초안 생성',
  UPDATE_DRAFT: '초안 저장',
  DISCARD_DRAFT: '초안 폐기',
  PUBLISH: '도시 게시',
  SAFETY_PUBLISH: '안전정보 게시',
  PHOTO_CORRECT: '사진 저작자 정정',
  PHOTO_BLOCK: '사진 차단',
  PHOTO_REVIEW: '사진 권리 재검수',
  PHOTO_RELEASE: '사진 차단 해제',
  UNPUBLISH: '도시 비공개 전환',
  SET_VISIBILITY: '공개 상태 변경',
  DELETE: '도시 삭제',
};

export const actionName = (action) =>
  Object.hasOwn(actions, action) ? actions[action] : '기타 변경';
export const isCityNumber = (input) =>
  typeof input === 'string' &&
  /^[1-9]\d{0,18}$/.test(input) &&
  BigInt(input) <= 9223372036854775807n;

const clock = new Intl.DateTimeFormat('ko-KR', {
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  timeZone: 'Asia/Seoul',
  hour12: false,
});
export function auditTime(value) {
  return value && Number.isFinite(Date.parse(value)) ? clock.format(new Date(value)) : null;
}

const visibility = { PUBLIC: '공개', HIDDEN: '비공개', PREPARING: '준비 중' };
const safetyKinds = { LOCAL_CAUTION: '현지 유의사항', OFFICIAL_ADVISORY: '공식 여행경보' };
const assessments = { CAUTION: '주의', ISSUED: '발령', NOT_ISSUED: '미발령' };
const coverage = { WHOLE_CITY: '도시 전체', PART_OF_CITY: '도시 일부' };
const scopes = { COUNTRY_WIDE: '전국', REGION: '지역', CITY: '도시', SPECIFIC_PLACE: '특정 장소' };
const sources = { SELF: '직접 촬영', CC0: 'CC0', CC_BY: 'CC BY' };

function text(value) {
  return typeof value === 'string' || Number.isFinite(value) ? String(value) : '';
}

function references(item) {
  return item.sources
    ?.map(
      ({ sourceDocument, checkedAt }) =>
        `${text(sourceDocument.title)} #${text(sourceDocument.id)} · ${checkedAt ? '확인' : '미확인'}`,
    )
    .join('\n');
}

function safetyFields(add, safety) {
  if (!safety) return;
  add('안전정보', { '확인 상태': reviewStates[safety.reviewState] });
  // 안전 항목은 저장 시 ID가 다시 부여되므로 표시 순서별 내용을 비교함.
  for (const item of safety.items ?? []) {
    add(`안전정보 ${text(item.displayOrder)}번`, {
      종류: safetyKinds[item.kind],
      제목: item.title,
      본문: item.body,
      '게시 상태': reliabilityStatuses[item.reliabilityStatus],
      '경보 여부': assessments[item.assessment],
      '공식 단계': safetyLevels[item.officialLevel],
      '적용 범위': scopes[item.scopeType],
      '원문 범위': item.originalScopeText,
      '도시 범위': coverage[item.cityCoverage],
      '범위 설명': item.cityScopeNote,
      시작: auditTime(item.effectiveFrom),
      종료: auditTime(item.effectiveUntil),
      출처: references(item),
    });
  }
}

function rightsFields(asset) {
  return {
    작품명: asset.workTitle,
    저작자: asset.creatorName,
    라이선스: asset.licenseName,
    '권리 확인': asset.rightsCheckedAt ? auditTime(asset.rightsCheckedAt) : '미확인',
    '차단 상태': asset.blockedAt ? '차단' : '차단 없음',
  };
}

function draftFields(add, data) {
  const draft = data.draft ?? data;
  const coords = draft.coordinates ?? draft;
  add('', {
    국가: data.country?.nameKo || (data.countryId && '#' + text(data.countryId)),
    '한글 도시명': draft.nameKo,
    '영문 도시명': draft.nameEn,
    '한 줄 소개': draft.tagline,
    위도: coords.latitude,
    경도: coords.longitude,
    태그:
      data.tags?.map((tag) => text(tag.labelKo)).join(', ') ||
      draft.tagIds?.map((id) => '#' + text(id)).join(', '),
  });
  for (const item of draft.contentItems ?? []) {
    add(`${contentKinds[item.kind] || '문안'} #${text(item.id)}`, {
      제목: item.title,
      본문: item.body,
      선정: item.isSelected ? '선정' : '미선정',
      '표시 순서': item.displayOrder,
      삽화: item.illustrationCode,
      출처: references(item),
    });
  }
  for (const photo of draft.photos ?? []) {
    add(`사진 #${text(photo.asset.id)}`, {
      '표시 순서': photo.displayOrder,
      '대체 텍스트': photo.altText,
      설명: photo.caption,
      '가로 초점': photo.focusX,
      '세로 초점': photo.focusY,
      ...rightsFields(photo.asset),
    });
  }
  safetyFields(add, data.safety ?? draft.safetyDraft);
}

function deletionFields(add, data) {
  // 삭제 직전 기록은 초안 응답과 달리 보존된 DB 행들을 포함함.
  add('', {
    국가: data.country?.name_ko,
    '공개 상태': visibility[data.city?.visibility],
    '도시 버전 수': data.revisions?.length,
    '사진 수': data.photos?.length,
    '안전정보 버전 수': data.safetyRevisions?.length,
  });
  for (const [label, id] of [
    ['게시본', data.city?.published_revision_id],
    ['초안', data.city?.draft_revision_id],
  ]) {
    const revision = data.revisions?.find((row) => row.id === id);
    if (revision)
      add(label, {
        '한글 도시명': revision.name_ko,
        '영문 도시명': revision.name_en,
        '한 줄 소개': revision.tagline,
      });
  }
}

// URL, 파일 경로, 증빙, 내부 검토 메모 등은 제외하고 표시할 항목만 선택함.
function snapshot(action, data) {
  const fields = new Map();
  function add(group, values) {
    for (const [label, value] of Object.entries(values)) {
      if (text(value)) fields.set(group ? group + ' · ' + label : label, text(value));
    }
  }
  if (!data) return fields;
  switch (action) {
    case 'DELETE':
      deletionFields(add, data);
      break;
    case 'SET_VISIBILITY':
    case 'UNPUBLISH':
      add('', { '공개 상태': visibility[data.visibility] });
      break;
    case 'SAFETY_PUBLISH':
      safetyFields(add, data);
      break;
    case 'PHOTO_CORRECT':
    case 'PHOTO_BLOCK':
    case 'PHOTO_REVIEW':
    case 'PHOTO_RELEASE':
      add(`사진 #${text(data.photoId)}`, {
        ...rightsFields(data),
        '출처 유형': sources[data.sourceKind],
        '공개 여부': data.publiclyVisible ? '공개' : '비공개',
        '권리 버전': data.rightsVersion,
      });
      break;
    case 'CREATE_DRAFT':
    case 'UPDATE_DRAFT':
    case 'DISCARD_DRAFT':
    case 'PUBLISH':
      draftFields(add, data);
      break;
  }
  return fields;
}

export function auditChanges({ action, beforeData, afterData }) {
  const before = snapshot(action, beforeData);
  const after = snapshot(action, afterData);
  return [...new Set([...before.keys(), ...after.keys()])]
    .filter((label) => before.get(label) !== after.get(label))
    .map((label) => ({ label, before: before.get(label), after: after.get(label) }));
}
