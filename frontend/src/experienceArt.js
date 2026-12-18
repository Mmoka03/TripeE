// 서버의 코드만 파일명으로 사용함. 경로나 외부 주소를 해석하지 않음.
export function artworkUrl(code, retry = false) {
  if (typeof code !== 'string' || !/^[A-Z][A-Z0-9_]{0,29}$/.test(code)) return null;
  return '/illustrations/' + code + '.svg' + (retry ? '?retry=1' : '');
}

export function experienceArt(items) {
  const codes = items.map((item) => item.illustrationCode);
  const assigned = codes.filter((code) => artworkUrl(code));
  const duplicates = new Set(assigned.filter((code, i) => assigned.indexOf(code) !== i));
  return {
    complete: items.length > 0 && assigned.length === items.length,
    count: assigned.length,
    duplicates,
  };
}

const normalize = (value) =>
  value
    .normalize('NFKC')
    .toLowerCase()
    .replace(/[\s·_-]/g, '');

export function searchArt(catalog, query, group) {
  const words = query.trim().split(/\s+/).map(normalize);
  return catalog.filter((entry) => {
    if (group && entry.group !== group) return false;
    const keys = [entry.code, entry.label, entry.group, entry.keywords].map(normalize);
    return words.every((word) => keys.some((key) => key.includes(word)));
  });
}
