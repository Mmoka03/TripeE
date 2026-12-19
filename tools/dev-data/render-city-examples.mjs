import { readFile, writeFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';

export function renderCityExamples(data) {
  const countryCount = new Set(data.cities.map((c) => c.country.code)).size;
  const lines = [
    '# 속도 검수용 도시 예시 데이터 100개',
    '',
    `전 세계 ${countryCount}개국의 도시 ${data.cities.length}개임. 도시명·국가·좌표는 Natural Earth의 공개 도시 자료에서 추출했으며 한국어 표시명과 일반적인 영어 표시명은 편집함. 여행지 추천 순위나 최신 인구 순위가 아님.`,
    '',
    '- 공통 상태: `PREPARING`(정보 준비 중). 지도 핀·목록·검색·관리자 조회용이며 사진·여행 본문·안전 평가를 포함하지 않음.',
    '- 좌표: 원본 GeoJSON Point의 `[경도, 위도]`를 API의 `latitude`(위도)·`longitude`(경도)로 변환하고 소수점 6자리로 반올림함. 도시 대표 지점이며 행정구역 경계나 정밀 주소가 아님.',
    '- 한 줄 소개: `[city-examples-v1:ne-원본ID] 국가 · 도시 — 속도 검수용 예시.` 형식임.',
    '- DB ID는 등록 시 생성되므로 원본 식별자와 별도로 관리함. 원본 ID는 행별 검증·중복 방지에 사용함.',
    '',
    '## 출처',
    '',
    `- [Natural Earth Populated Places](${data.source.pageUrl}): 도시·주요 취락의 이름과 점 위치 자료.`,
    `- [실제로 사용한 고정 버전 GeoJSON](${data.source.url})`,
    `- [이용 조건](${data.source.termsUrl}): 퍼블릭 도메인 지도 자료.`,
    `- 원본 커밋: \`${data.source.commit}\``,
    `- 원본 파일 SHA-256: \`${data.source.sha256}\``,
    '- 재사용 데이터: [city-examples-100.json](../tools/dev-data/city-examples-100.json). 등록 절차·검증 결과는 데이터 문서와 분리해 [개발 데이터 안내](../tools/dev-data/README.md)에 기록함.',
    '',
    '## 도시 목록',
    '',
  ];
  const regions = [...new Set(data.cities.map((c) => c.region))];
  let index = 0;
  for (const region of regions) {
    const cities = data.cities.filter((c) => c.region === region);
    lines.push(
      `### ${region} · ${cities.length}개`,
      '',
      '| 번호 | 국가 | 코드 | 한국어 표시명 | 영어 표시명 | 위도 | 경도 | 원본 ID |',
      '| ---: | --- | --- | --- | --- | ---: | ---: | --- |',
    );
    for (const city of cities)
      lines.push(
        `| ${++index} | ${city.country.nameKo} | ${city.country.code} | ${city.nameKo} | ${city.nameEn} | ${city.coordinates.latitude.toFixed(6)} | ${city.coordinates.longitude.toFixed(6)} | ${city.naturalEarth.id} |`,
      );
    lines.push('');
  }
  return lines.join('\n');
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const data = JSON.parse(
    await readFile(new URL('./city-examples-100.json', import.meta.url), 'utf8'),
  );
  await writeFile(
    new URL('../../docs/city-examples-100.md', import.meta.url),
    renderCityExamples(data),
  );
}
