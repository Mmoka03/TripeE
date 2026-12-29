export function cityInput(values) {
  const value = (key) => values[key]?.trim() || null;
  const countryId = value('countryId');
  const nameKo = value('nameKo');
  const nameEn = value('nameEn');
  const tagline = value('tagline');
  const latitude = value('latitude');
  const longitude = value('longitude');
  const errors = {};
  if (!countryId) errors.countryId = '국가를 선택해 주세요.';
  if (!nameKo && !nameEn) errors.nameKo = '한글명과 영문명 중 하나 이상을 입력해 주세요.';
  for (const key of ['nameKo', 'nameEn', 'tagline']) {
    const limit = key === 'tagline' ? 200 : 150;
    if ([...(value(key) || '')].length > limit) errors[key] = limit + '자 이내로 입력해 주세요.';
  }
  if (latitude || longitude) {
    for (const [key, limit] of [
      ['latitude', 90],
      ['longitude', 180],
    ]) {
      const text = value(key);
      if (!text) errors[key] = '위도와 경도를 함께 입력해 주세요.';
      else if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)$/.test(text) || Math.abs(Number(text)) > limit)
        errors[key] = '−' + limit + '부터 ' + limit + ' 사이의 숫자를 입력해 주세요.';
    }
  }
  if (Object.keys(errors).length) return { errors };
  return {
    body: {
      countryId,
      nameKo,
      nameEn,
      tagline,
      coordinates: latitude ? { latitude: Number(latitude), longitude: Number(longitude) } : null,
    },
  };
}

// 같은 이름만으로는 도시를 구별할 수 없음. 후보가 달라지면 이전 확인을 재사용하지 않음.
export function registrationStep(body, items, confirmed = []) {
  if (items.some((city) => city.nameMatch && city.coordinateMatch)) return 'duplicate';
  if (items.some((city) => city.nameMatch) && !body.coordinates) return 'coordinates';
  if (
    items.length !== confirmed.length ||
    items.some(
      (city) =>
        !confirmed.some(
          (prev) =>
            prev.id === city.id &&
            prev.nameKo === city.nameKo &&
            prev.nameEn === city.nameEn &&
            prev.nameMatch === city.nameMatch &&
            prev.coordinateMatch === city.coordinateMatch &&
            prev.coordinates?.latitude === city.coordinates?.latitude &&
            prev.coordinates?.longitude === city.coordinates?.longitude,
        ),
    )
  )
    return 'confirm';
  return 'create';
}

export function locationLabel(city) {
  const point = city.coordinates;
  return point ? point.latitude + ', ' + point.longitude : '위치 미등록';
}
