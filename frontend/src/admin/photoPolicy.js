export const licenses = [
  { name: '직접 촬영', kind: 'SELF', url: null },
  { name: 'CC0 1.0', kind: 'CC0', url: 'https://creativecommons.org/publicdomain/zero/1.0/' },
  ...['4.0', '3.0', '2.5', '2.0', '1.0'].map((version) => ({
    name: 'CC BY ' + version,
    kind: 'CC_BY',
    url: 'https://creativecommons.org/licenses/by/' + version + '/',
  })),
];

export function photoMetadata(data) {
  const value = (k) => data.get(k)?.trim() || null;
  const terms = licenses.find((l) => l.name === value('licenseName'));
  const personal = terms?.kind === 'SELF';
  return {
    sourceKind: terms?.kind,
    workTitle: value('workTitle'),
    creatorName: value('creatorName'),
    sourceUrl: personal ? null : value('sourceUrl'),
    licenseName: personal ? null : terms?.name,
    licenseUrl: terms?.url,
    usageNote: value('usageNote'),
    rightsConfirmed: data.has('rightsConfirmed'),
    evidence: data.get('evidence'),
  };
}

export function rightsIssue(info) {
  return rightsViolation(info)?.message || '';
}

export function rightsViolation(info) {
  if (!info.sourceKind) return { field: 'licenseName', message: '이용 조건을 선택해 주세요.' };
  if (info.sourceKind !== 'SELF') {
    try {
      const url = new URL(info.sourceUrl);
      if (!['http:', 'https:'].includes(url.protocol))
        return { field: 'sourceUrl', message: '원문은 http 또는 https 주소를 사용해 주세요.' };
    } catch {
      return { field: 'sourceUrl', message: '사진 원문 주소를 확인해 주세요.' };
    }
  }
  if (info.sourceKind !== 'CC0' && !info.creatorName)
    return { field: 'creatorName', message: '저작자 이름을 입력해 주세요.' };
  if (info.sourceKind === 'SELF' && !info.usageNote)
    return { field: 'usageNote', message: '직접 촬영한 장소와 시점 등 이용 근거를 기록해 주세요.' };
  if (
    info.evidence?.size &&
    (!['image/jpeg', 'image/png'].includes(info.evidence.type) ||
      info.evidence.size > 10 * 1024 * 1024)
  )
    return {
      field: 'evidence',
      message: '증빙은 10 MiB 이하의 JPG 또는 PNG 파일로 첨부해 주세요.',
    };
  if (!info.rightsConfirmed)
    return { field: 'rightsConfirmed', message: '사진과 이용 조건을 확인해 주세요.' };
  return null;
}
export function focusPoint(x, y) {
  const percent = (n) => Math.round(Math.min(1, Math.max(0, n)) * 100);
  return { focusX: percent(x), focusY: percent(y) };
}
