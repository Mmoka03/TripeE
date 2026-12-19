import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { renderCityExamples } from './render-city-examples.mjs';

const data = JSON.parse(
  await readFile(new URL('./city-examples-100.json', import.meta.url), 'utf8'),
);
test('도시 예시는 중복 없는 100개 도시와 53개국·5개 지역으로 구성됨', () => {
  assert.equal(data.cities.length, 100);
  assert.equal(new Set(data.cities.map((c) => c.fixtureKey)).size, 100);
  assert.equal(new Set(data.cities.map((c) => `${c.country.code}:${c.nameEn}`)).size, 100);
  assert.equal(new Set(data.cities.map((c) => c.country.code)).size, 53);
  assert.equal(new Set(data.cities.map((c) => c.region)).size, 5);
  assert.equal(data.visibility, 'PREPARING');
  assert.match(data.source.url, new RegExp(`/${data.source.commit}/`));
  assert.match(data.source.sha256, /^[a-f0-9]{64}$/);
});
test('좌표 순서·반구와 국가 사전이 일관됨', () => {
  const countries = new Map();
  for (const c of data.cities) {
    assert.match(c.country.code, /^[A-Z]{2}$/);
    if (countries.has(c.country.code)) assert.deepEqual(c.country, countries.get(c.country.code));
    countries.set(c.country.code, c.country);
    assert.ok(Math.abs(c.coordinates.latitude) <= 90);
    assert.ok(Math.abs(c.coordinates.longitude) <= 180);
    assert.equal(c.fixtureKey, `ne-${c.naturalEarth.id}`);
    assert.ok(c.tagline.startsWith(`[city-examples-v1:${c.fixtureKey}]`));
    assert.ok(c.tagline.length <= 200);
  }
  const seoul = data.cities.find((c) => c.nameEn === 'Seoul').coordinates;
  assert.ok(
    seoul.latitude > 37 && seoul.latitude < 38 && seoul.longitude > 126 && seoul.longitude < 128,
  );
  assert.ok(data.cities.find((c) => c.nameEn === 'New York').coordinates.longitude < 0);
  assert.ok(data.cities.find((c) => c.nameEn === 'Sydney').coordinates.latitude < 0);
});
test('별도 예시 문서의 도시 100개가 재사용 JSON과 일치함', async () => {
  const markdown = await readFile(
    new URL('../../docs/city-examples-100.md', import.meta.url),
    'utf8',
  );
  const rows = (text) =>
    text
      .split('\n')
      .filter((line) => /^\|\s*\d+\s*\|/.test(line))
      .map((line) =>
        line
          .split('|')
          .map((cell) => cell.trim())
          .filter(Boolean),
      );
  assert.deepEqual(rows(markdown), rows(renderCityExamples(data)));
  assert.equal(rows(markdown).length, 100);
});
