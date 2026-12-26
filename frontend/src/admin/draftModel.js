export const contentKinds = {
  EXPERIENCE: '대표 경험',
  VISIT_PERIOD: '방문 시기',
  ARRIVAL: '도시로 이동',
  LOCAL_TRANSPORT: '현지 이동',
  CONSIDERATION: '여행 전 고려사항',
};
const nullable = (value) => (typeof value === 'string' && !value.trim() ? null : value);

// 저장 전에는 여러 항목의 ID가 모두 null이므로 화면에서만 editKey를 사용함.
export const contentItemKey = (item) => item.id ?? item.editKey;

export function newContentItem(items, kind) {
  const orders = items
    .filter((item) => item.kind === kind)
    .map((item) => Number(item.displayOrder));
  return {
    id: null,
    editKey: crypto.randomUUID(),
    kind,
    title: '',
    body: '',
    displayOrder: Math.max(0, ...orders) + 1,
    isSelected: true,
    sources: [],
  };
}

export function linkContentSource(sources, doc) {
  if (sources.some((source) => source.sourceDocument.id === doc.id)) return sources;
  return [...sources, { sourceDocument: doc, evidenceNote: '', reviewAction: 'KEEP' }];
}

export function changeContentItem(items, index, key, value) {
  return items.map((item, i) => {
    if (i !== index) return item;
    const changed = { ...item, [key]: value };
    if (key === 'title' || key === 'body') {
      changed.sources = item.sources.map((source) => ({ ...source, reviewAction: 'KEEP' }));
    }
    return changed;
  });
}

export function contentRemovalPrompt(item) {
  const name = item.title?.trim() || contentKinds[item.kind];
  if (item.id !== null)
    return `‘${name}’ 항목과 연결한 근거를 초안에서 삭제할까요? 초안을 저장해야 반영되고 현재 공개본은 유지돼요.`;
  if (
    item.title ||
    item.body ||
    item.sources.length ||
    item.illustrationCode ||
    !item.isSelected ||
    typeof item.displayOrder === 'string'
  )
    return `‘${name}’ 추가를 취소할까요? 이 항목에 입력한 내용과 연결한 근거가 사라져요.`;
  return null;
}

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
  return safetyPublicationProblem(form)?.message ?? null;
}

export function safetyPublicationProblem(form) {
  const review = (message) => ({ field: 'reviewState', message });
  if (form.reviewState === 'UNVERIFIED' && form.items.length)
    return review('항목이 있으면 전체 확인 상태를 일부 확인 또는 확인 완료로 선택해주세요.');
  if (form.reviewState !== 'UNVERIFIED' && !form.items.length)
    return review('확인한 항목을 추가하거나 전체 확인 상태를 미확인으로 바꿔주세요.');
  if (
    form.reviewState === 'CHECKED' &&
    !form.items.some((item) => item.kind === 'OFFICIAL_ADVISORY')
  )
    return review('확인 완료로 게시하려면 공식 여행경보 항목이 필요해요.');
  const orders = new Set();
  for (const [index, item] of form.items.entries()) {
    const problem = (field, message, sourceIndex) => ({
      index,
      field,
      sourceIndex,
      message: `${index + 1}번 항목 · ${message}`,
    });
    const missing = [
      'scopeType',
      'cityCoverage',
      'title',
      'body',
      'originalScopeText',
      'cityScopeNote',
    ].find((key) => !item[key]?.trim());
    if (missing) return problem(missing, '제목, 본문, 적용 지역과 도시 범위를 채워주세요.');
    const order = Number(item.displayOrder);
    if (!Number.isInteger(order) || order < 1 || orders.has(order))
      return problem('displayOrder', '노출 순서는 겹치지 않는 양의 정수로 입력해주세요.');
    orders.add(order);
    if (
      item.effectiveUntil &&
      item.effectiveFrom &&
      Date.parse(item.effectiveUntil) <= Date.parse(item.effectiveFrom)
    )
      return problem('effectiveUntil', '예정 종료 시각은 시작 시각보다 늦어야 해요.');
    const checked = item.sources.filter(
      (s) => (s.checkedAt || s.reviewAction === 'CONFIRM') && s.evidenceNote?.trim(),
    );
    const missingNote = item.sources.findIndex(
      (s) => s.reviewAction === 'CONFIRM' && !s.evidenceNote?.trim(),
    );
    if (missingNote >= 0 || !checked.length) {
      const sourceIndex = Math.max(0, missingNote);
      const source = item.sources[sourceIndex];
      if (!source)
        return problem('sources', '출처를 연결한 다음 원문을 대조하고 검토 근거를 입력해주세요.');
      const field = !source.evidenceNote?.trim()
        ? 'evidenceNote'
        : item.reliabilityStatus === 'RECHECKING'
          ? 'reliabilityStatus'
          : 'reviewAction';
      return problem(field, '원문을 대조하고 해당 출처의 검토 근거를 입력해주세요.', sourceIndex);
    }
    if (item.reliabilityStatus === 'RECHECKING') {
      if (checked.some((s) => !s.checkedAt || s.reviewAction === 'CONFIRM'))
        return problem('reliabilityStatus', '재확인 중에는 기존 원문 확인일을 유지해주세요.');
      // 서버가 직전 공개 문안과 근거를 비교함. 이전 자료는 발행 주체가 미분류일 수 있음.
      continue;
    }
    const publishers = checked.map((s) => s.sourceDocument.publisherType);
    if (item.kind === 'OFFICIAL_ADVISORY' && !publishers.includes('GOVERNMENT'))
      return problem('sources', '발령 기관의 원문을 연결하고 대조해주세요.');
    if (
      item.kind === 'LOCAL_CAUTION' &&
      !publishers.some((v) => ['GOVERNMENT', 'TOURISM', 'OPERATOR'].includes(v)) &&
      !item.exceptionReason?.trim()
    )
      return problem('exceptionReason', '비공식 출처만으로 게시하려면 예외 승인 사유가 필요해요.');
    if (
      item.reliabilityStatus === 'CONFLICT' &&
      (!item.conflictSummary?.trim() ||
        new Set(checked.map((s) => s.sourceDocument.url.split('#')[0])).size < 2)
    )
      return problem(
        item.conflictSummary?.trim() ? 'sources' : 'conflictSummary',
        '상충하는 원문을 두 곳 이상 대조하고 여행자에게 차이를 설명해주세요.',
      );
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
      return problem(
        !item.effectiveUntil || Date.parse(item.effectiveUntil) > Date.now()
          ? 'effectiveUntil'
          : 'sources',
        '예정 종료 시각 이후 대조한 출처가 필요해요.',
      );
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
  return [...new Set(draftIssues(form).map((issue) => issue.message))];
}

export function draftIssues(form) {
  const errors = [];
  const issue = (field, message) => errors.push({ field, message });
  const length = (value, max, label, field) => {
    if ([...(value || '')].length > max) issue(field, `${label}은 ${max}자 이하여야 해요.`);
  };
  length(form.nameKo, 150, '도시 한글명', 'basic.nameKo');
  length(form.nameEn, 150, '도시 영문명', 'basic.nameEn');
  length(form.tagline, 200, '한 줄 소개', 'basic.tagline');
  const { latitude, longitude } = form.coordinates;
  if (String(latitude).trim() || String(longitude).trim()) {
    for (const [key, value, label, max] of [
      ['latitude', latitude, '위도', 90],
      ['longitude', longitude, '경도', 180],
    ]) {
      if (
        !String(value).trim() ||
        !Number.isFinite(Number(value)) ||
        Math.abs(Number(value)) > max
      ) {
        issue('basic.' + key, `${label}를 -${max}에서 ${max} 사이로 입력해 주세요.`);
      }
    }
  }
  const orders = new Set();
  function order(value, group, field) {
    const number = Number(value);
    const key = `${group}:${number}`;
    if (!Number.isInteger(number) || number < 1 || number > 2147483647 || orders.has(key))
      issue(field, `${group}의 노출 순서는 겹치지 않는 양의 정수여야 해요.`);
    orders.add(key);
  }
  form.photos.forEach((photo, index) => {
    const prefix = `photos.${index}.`;
    if (
      (photo.focusX !== undefined || photo.focusY !== undefined) &&
      ![photo.focusX, photo.focusY].every((v) => Number.isInteger(v) && v >= 0 && v <= 100)
    )
      issue(prefix + 'focus', '사진 초점은 가로와 세로 모두 0~100 사이 정수로 지정해 주세요.');
    order(photo.displayOrder, '사진', prefix + 'displayOrder');
    length(photo.altText, 500, '사진 대체 텍스트', prefix + 'altText');
    length(photo.caption, 1000, '사진 설명', prefix + 'caption');
  });
  form.contentItems.forEach((item, index) => {
    const prefix = `content.${index}.`;
    order(item.displayOrder, contentKinds[item.kind], prefix + 'displayOrder');
    length(item.title, 200, '제목', prefix + 'title');
    length(item.body, 3000, '본문', prefix + 'body');
    item.sources.forEach((source, s) => {
      const field = prefix + 'evidenceNote.' + s;
      length(source.evidenceNote, 4000, '출처 근거', field);
      if (source.reviewAction === 'CONFIRM' && !source.evidenceNote?.trim())
        issue(field, '출처 확인을 기록하려면 근거 메모가 필요해요.');
    });
  });
  return errors;
}
