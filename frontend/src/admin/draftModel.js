export const contentKinds = {
  EXPERIENCE: '대표 경험',
  CONSIDERATION: '여행 전 고려사항',
  VISIT_PERIOD: '방문 시기',
  ARRIVAL: '도시로 이동',
  LOCAL_TRANSPORT: '현지 이동',
};
const nullable = (value) => (typeof value === 'string' && !value.trim() ? null : value);

// 공개 상세와 같은 순서로 보여주며 대표 경험은 선정 항목 중 앞의 세 개를 노출함.
export function publicPreviewItems(items) {
  return ['EXPERIENCE', 'VISIT_PERIOD', 'ARRIVAL', 'LOCAL_TRANSPORT', 'CONSIDERATION'].flatMap(
    (kind) => {
      const selected = items
        .filter((item) => item.kind === kind && item.isSelected)
        .sort((a, b) => a.displayOrder - b.displayOrder);
      return kind === 'EXPERIENCE' ? selected.slice(0, 3) : selected;
    },
  );
}
const sources = (items) =>
  items.map((source) => ({
    sourceDocumentId: source.sourceDocument.id,
    evidenceNote: nullable(source.evidenceNote),
    reviewAction: source.reviewAction || 'KEEP',
  }));
const safetyFields = [
  'kind',
  'assessment',
  'officialLevel',
  'scopeType',
  'originalScopeText',
  'cityCoverage',
  'cityScopeNote',
  'title',
  'body',
  'displayOrder',
  'effectiveFrom',
  'effectiveUntil',
];

export function safetyToWrite(form) {
  return {
    reviewState: form.reviewState,
    items: form.items.map((item) => ({
      ...Object.fromEntries(safetyFields.map((key) => [key, nullable(item[key])])),
      displayOrder: Number(item.displayOrder),
      reliabilityStatus: item.reliabilityStatus || 'ACTIVE',
      conflictSummary: nullable(item.conflictSummary) ?? null,
      exceptionReason: nullable(item.exceptionReason) ?? null,
      sources: item.sources.map((source) => ({
        sourceDocumentId: source.sourceDocument.id,
        evidenceNote: nullable(source.evidenceNote) ?? null,
        evidenceExcerpt: nullable(source.evidenceExcerpt) ?? null,
        reviewAction: source.reviewAction || 'KEEP',
      })),
    })),
  };
}

export function safetyPublicationIssue(form) {
  if (form.reviewState === 'UNVERIFIED' && form.items.length)
    return '항목이 있으면 전체 확인 상태를 일부 확인 또는 확인 완료로 선택해주세요.';
  if (form.reviewState !== 'UNVERIFIED' && !form.items.length)
    return '확인한 항목을 추가하거나 전체 확인 상태를 미확인으로 바꿔주세요.';
  if (
    form.reviewState === 'CHECKED' &&
    !form.items.some((item) => item.kind === 'OFFICIAL_ADVISORY')
  )
    return '확인 완료로 게시하려면 공식 여행경보 항목이 필요해요.';
  const orders = new Set();
  for (const [index, item] of form.items.entries()) {
    const prefix = `${index + 1}번 항목 · `;
    if (
      ['title', 'body', 'scopeType', 'originalScopeText', 'cityCoverage', 'cityScopeNote'].some(
        (key) => !item[key]?.trim(),
      )
    )
      return prefix + '제목, 본문, 적용 지역과 도시 범위를 채워주세요.';
    const order = Number(item.displayOrder);
    if (!Number.isInteger(order) || order < 1 || orders.has(order))
      return prefix + '노출 순서는 겹치지 않는 양의 정수로 입력해주세요.';
    orders.add(order);
    if (
      item.effectiveUntil &&
      item.effectiveFrom &&
      Date.parse(item.effectiveUntil) <= Date.parse(item.effectiveFrom)
    )
      return prefix + '예정 종료 시각은 시작 시각보다 늦어야 해요.';
    const checked = item.sources.filter(
      (s) => (s.checkedAt || s.reviewAction === 'CONFIRM') && s.evidenceNote?.trim(),
    );
    if (
      item.sources.some((s) => s.reviewAction === 'CONFIRM' && !s.evidenceNote?.trim()) ||
      !checked.length
    )
      return prefix + '원문을 대조하고 해당 출처의 검토 근거를 입력해주세요.';
    if (item.reliabilityStatus === 'RECHECKING') {
      if (checked.some((s) => !s.checkedAt || s.reviewAction === 'CONFIRM'))
        return prefix + '재확인 중에는 기존 원문 확인일을 유지해주세요.';
      // 서버가 직전 공개 문안과 근거를 비교함. 이전 자료는 발행 주체가 미분류일 수 있음.
      continue;
    }
    const publishers = checked.map((s) => s.sourceDocument.publisherType);
    if (item.kind === 'OFFICIAL_ADVISORY' && !publishers.includes('GOVERNMENT'))
      return prefix + '발령 기관의 원문을 연결하고 대조해주세요.';
    if (
      item.kind === 'LOCAL_CAUTION' &&
      !publishers.some((v) => ['GOVERNMENT', 'TOURISM', 'OPERATOR'].includes(v)) &&
      !item.exceptionReason?.trim()
    )
      return prefix + '비공식 출처만으로 게시하려면 예외 승인 사유가 필요해요.';
    if (
      item.reliabilityStatus === 'CONFLICT' &&
      (!item.conflictSummary?.trim() ||
        new Set(checked.map((s) => s.sourceDocument.url.split('#')[0])).size < 2)
    )
      return prefix + '상충하는 원문을 두 곳 이상 대조하고 여행자에게 차이를 설명해주세요.';
    if (
      item.reliabilityStatus === 'ENDED' &&
      (!item.effectiveUntil ||
        Date.parse(item.effectiveUntil) > Date.now() ||
        !checked.some((s) => {
          const publisher = s.sourceDocument.publisherType;
          const canConfirm =
            item.kind === 'OFFICIAL_ADVISORY'
              ? publisher === 'GOVERNMENT'
              : ['GOVERNMENT', 'TOURISM', 'OPERATOR'].includes(publisher) ||
                Boolean(item.exceptionReason?.trim());
          return (
            canConfirm &&
            (s.reviewAction === 'CONFIRM' ||
              Date.parse(s.checkedAt) >= Date.parse(item.effectiveUntil))
          );
        }))
    )
      return prefix + '예정 종료 시각 이후 대조한 출처가 필요해요.';
  }
  return null;
}

export function draftToForm(draft) {
  return {
    ...structuredClone(draft),
    coordinates: {
      latitude: draft.coordinates?.latitude?.toString() ?? '',
      longitude: draft.coordinates?.longitude?.toString() ?? '',
    },
  };
}

export function draftToWrite(form) {
  const { latitude, longitude } = form.coordinates;
  return {
    nameKo: nullable(form.nameKo),
    nameEn: nullable(form.nameEn),
    tagline: nullable(form.tagline),
    coordinates:
      !String(latitude).trim() && !String(longitude).trim()
        ? null
        : {
            latitude: Number(latitude),
            longitude: Number(longitude),
          },
    tagIds: [...form.tagIds],
    photos: form.photos.map((photo) => ({
      photoAssetId: photo.asset.id,
      ...(photo.focusX !== undefined || photo.focusY !== undefined
        ? { focusX: photo.focusX, focusY: photo.focusY }
        : {}),
      displayOrder: Number(photo.displayOrder),
      altText: nullable(photo.altText),
      caption: nullable(photo.caption),
    })),
    contentItems: form.contentItems.map((item) => ({
      id: item.id,
      kind: item.kind,
      ...(item.kind === 'EXPERIENCE' && item.illustrationCode !== undefined
        ? { illustrationCode: item.illustrationCode }
        : {}),
      title: nullable(item.title),
      body: nullable(item.body),
      displayOrder: Number(item.displayOrder),
      isSelected: item.isSelected,
      sources: sources(item.sources),
    })),
    safetyDraft: form.safetyDraft === null ? null : safetyToWrite(form.safetyDraft),
  };
}

export function validateDraftForm(form) {
  const errors = [];
  const length = (value, max, label) => {
    if ([...(value || '')].length > max) errors.push(`${label}은 ${max}자 이하여야 해요.`);
  };
  length(form.nameKo, 150, '도시 한글명');
  length(form.nameEn, 150, '도시 영문명');
  length(form.tagline, 200, '한 줄 소개');
  const { latitude, longitude } = form.coordinates;
  if (String(latitude).trim() || String(longitude).trim()) {
    if (
      !String(latitude).trim() ||
      !String(longitude).trim() ||
      !Number.isFinite(Number(latitude)) ||
      !Number.isFinite(Number(longitude)) ||
      Math.abs(Number(latitude)) > 90 ||
      Math.abs(Number(longitude)) > 180
    )
      errors.push('위도와 경도를 함께 입력하고 유효 범위를 확인해주세요.');
  }
  const orders = new Set();
  function order(value, group) {
    const number = Number(value);
    const key = `${group}:${number}`;
    if (!Number.isInteger(number) || number < 1 || number > 2147483647 || orders.has(key))
      errors.push(`${group}의 노출 순서는 겹치지 않는 양의 정수여야 해요.`);
    orders.add(key);
  }
  form.photos.forEach((photo) => {
    if (
      (photo.focusX !== undefined || photo.focusY !== undefined) &&
      ![photo.focusX, photo.focusY].every((v) => Number.isInteger(v) && v >= 0 && v <= 100)
    )
      errors.push('사진 초점은 가로와 세로 모두 0~100 사이 정수로 지정해 주세요.');
    order(photo.displayOrder, '사진');
    length(photo.altText, 500, '사진 대체 텍스트');
    length(photo.caption, 1000, '사진 설명');
  });
  form.contentItems.forEach((item) => {
    order(item.displayOrder, contentKinds[item.kind]);
    length(item.title, 200, '제목');
    length(item.body, 3000, '본문');
    item.sources.forEach((source) => {
      length(source.evidenceNote, 4000, '출처 근거');
      if (source.reviewAction === 'CONFIRM' && !source.evidenceNote?.trim())
        errors.push('출처 확인을 기록하려면 근거 메모가 필요해요.');
    });
  });
  return [...new Set(errors)];
}
