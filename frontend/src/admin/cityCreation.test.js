import assert from 'node:assert/strict';
import test from 'node:test';
import { cityInput, registrationStep } from './cityCreation.js';

const base = { countryId: '9007199254740993', nameKo: '  나폴리  ' };

test('국가와 도시명 하나로 생성하고 미입력 선택 항목은 null로 전달함', () => {
  assert.deepEqual(cityInput(base).body, {
    countryId: base.countryId,
    nameKo: '나폴리',
    nameEn: null,
    coordinates: null,
    tagline: null,
  });
  assert.equal(cityInput({ ...base, nameKo: '  ', nameEn: ' Naples ' }).body.nameEn, 'Naples');
  assert.deepEqual(Object.keys(cityInput({ nameKo: '  ' }).errors), ['countryId', 'nameKo']);
  assert.equal(cityInput({ ...base, nameEn: 'A'.repeat(151) }).body, undefined);
  assert.equal(cityInput({ ...base, tagline: '나'.repeat(201) }).body, undefined);
});

test('좌표는 한 쌍으로 검증하며 0과 음수, 경계값을 유지함', () => {
  for (const [latitude, longitude] of [
    ['0', '0'],
    ['90', '-180'],
    ['-90', '180'],
    ['-35.01', '27.2'],
  ]) {
    assert.deepEqual(cityInput({ ...base, latitude, longitude }).body.coordinates, {
      latitude: +latitude,
      longitude: +longitude,
    });
  }
  for (const [latitude, longitude] of [
    ['', '12'],
    ['0', ' '],
    ['91', '0'],
    ['0', '-180.01'],
    ['0x10', '2'],
    ['12,2', '0'],
    ['0', 'NaN'],
  ]) {
    assert.ok(cityInput({ ...base, latitude, longitude }).errors);
  }
});

const same = { id: '1', nameMatch: true, coordinateMatch: false, coordinates: null };
const withPoint = { coordinates: { latitude: 0, longitude: 0 } };
test('신규 도시 좌표는 선택이고 동명 후보가 있을 때만 필수임', () => {
  assert.equal(registrationStep({}, []), 'create');
  assert.equal(registrationStep({}, [same], [same]), 'coordinates');
  assert.equal(registrationStep(withPoint, [same]), 'confirm');
  assert.equal(registrationStep(withPoint, [same], [same]), 'create');
});
test('동명·동일 위치는 확인 여부와 무관하게 차단, 다른 이름의 같은 위치는 경고함', () => {
  const match = { ...same, ...withPoint, coordinateMatch: true };
  assert.equal(registrationStep(withPoint, [match], [match]), 'duplicate');
  const neighbor = { ...match, nameMatch: false };
  assert.equal(registrationStep(withPoint, [neighbor]), 'confirm');
  assert.equal(registrationStep(withPoint, [neighbor], [neighbor]), 'create');
});
test('후보가 추가 또는 변경되면 다시 확인함', () => {
  assert.equal(registrationStep(withPoint, [same, { ...same, id: '2' }], [same]), 'confirm');
  assert.equal(registrationStep(withPoint, [{ ...same, nameKo: '개정' }], [same]), 'confirm');
  assert.equal(registrationStep(withPoint, [], [same]), 'confirm');
});
