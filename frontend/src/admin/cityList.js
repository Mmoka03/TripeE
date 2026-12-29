export function draftName(city) {
  if (!city.publishedRevisionId) return '';
  return [
    city.draftNameKo !== city.nameKo && city.draftNameKo?.trim(),
    city.draftNameEn !== city.nameEn && city.draftNameEn?.trim(),
  ]
    .filter(Boolean)
    .join(' · ');
}

// 복귀 때는 이전 커서 대신 첫 페이지부터 읽어 이동·삭제된 행까지 한 번에 갱신함.
export async function loadCityList(api, query, previous, signal) {
  const append = previous?.query === query;
  const pages = append ? 1 : previous?.pages || 1;
  const items = new Map(append ? previous.items.map((city) => [city.id, city]) : []);
  let nextCursor = append ? previous.nextCursor : null;
  let loaded = append ? previous.pages : 0;
  let firstAdded = null;
  for (let index = 0; index < pages; index++) {
    const page = await api.cities({ ...query, cursor: nextCursor, signal });
    signal.throwIfAborted();
    for (const city of page.items) {
      if (append && !firstAdded && !items.has(city.id)) firstAdded = city.id;
      items.set(city.id, city);
    }
    loaded++;
    nextCursor = page.items.length ? page.nextCursor : null;
    if (!nextCursor) break;
  }
  return { query, items: [...items.values()], nextCursor, pages: loaded, firstAdded };
}
