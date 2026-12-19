import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { artworkUrl, experienceArt, searchArt } from '../src/experienceArt.js';

const root = new URL('../public/illustrations/', import.meta.url);
const read = (name) => readFileSync(new URL(name, root), 'utf8');
const catalog = JSON.parse(read('catalog.json'));

test('도시와 명소 검색어를 함께 적용하며 분류를 벗어난 항목은 제외함', () => {
  const torii = catalog.find((entry) => entry.code === 'TORII');
  assert.deepEqual(searchArt(catalog, '교토 torii', torii.group), [torii]);
  assert.deepEqual(searchArt(catalog, '교토 torii', '유럽'), []);
  assert.deepEqual(
    searchArt(catalog, '에펠 탑', '유럽').map((entry) => entry.code),
    ['EIFFEL_TOWER'],
  );
});

test('미지정 항목이 하나라도 있으면 글로 표시하고 중복 사용은 허용함', () => {
  const art = (...codes) => experienceArt(codes.map((illustrationCode) => ({ illustrationCode })));
  assert.equal(art().complete, false);
  assert.equal(art('TORII', null, 'BAMBOO').complete, false);
  assert.equal(art('TORII', 'BAMBOO', undefined).count, 2);
  assert.equal(art('TORII', 'TORII').complete, true);
  assert.deepEqual([...art('TORII', 'TORII', 'BAMBOO').duplicates], ['TORII']);
  assert.equal(artworkUrl('TORII', true), '/illustrations/TORII.svg?retry=1');
  for (const value of ['../TORII', 'https://example.org', 'A'.repeat(31), '', 'a'])
    assert.equal(artworkUrl(value), null);
});

// 자유 형식 SVG를 파싱하지 않고, 팀이 쓰는 선과 색면 두 형식만 허용함.
const header =
  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" width="64" height="64" fill="none" stroke="#183E42" stroke-width="2.15" stroke-linecap="round" stroke-linejoin="round">';
const shape =
  /^<path d="[Mm][0-9., AaCcHhLlMmQqSsTtVvZz-]+"( fill="#(183E42|C36343)" stroke="none")?\/>$/;

test('대표 경험 삽화 코드, 검색 정보, 실제 파일이 일치함', () => {
  const codes = new Set();
  assert.ok(catalog.length);
  for (const { code, label, group, keywords } of catalog) {
    assert.match(code, /^[A-Z][A-Z0-9_]{0,29}$/);
    assert.ok(!codes.has(code), '중복 코드 ' + code);
    codes.add(code);
    for (const text of [label, group, keywords])
      assert.ok(typeof text === 'string' && text.trim(), code);
  }
  const files = readdirSync(root).filter((name) => /\.svg$/i.test(name));
  assert.deepEqual(files.sort(), [...codes].map((code) => code + '.svg').sort());
});

test('삽화는 64×64, 2.15 굵기, 둥근 선, 청록과 선택적 적갈 색면을 사용함', () => {
  const seen = new Map();
  for (const { code } of catalog) {
    const lines = read(code + '.svg')
      .trim()
      .split(/\r?\n/)
      .map((line) => line.trim());
    assert.equal(lines.shift(), header, code);
    assert.equal(lines.pop(), '</svg>', code);
    assert.ok(lines.length > 0 && lines.some((line) => !line.includes('#C36343')), code);
    for (const line of lines) assert.match(line, shape, code + ' · ' + line);
    // 같은 형태를 다른 코드나 색으로 중복 등록하는 것을 방지함.
    const signature = lines.map((line) => line.split('"')[1]).join('|');
    assert.ok(!seen.has(signature), code + ' 중복 원본 ' + seen.get(signature));
    seen.set(signature, code);
  }
});
