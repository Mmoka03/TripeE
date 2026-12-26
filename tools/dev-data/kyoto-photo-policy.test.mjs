import assert from 'node:assert/strict';
import test from 'node:test';
import { selectKyotoPhotoId } from './kyoto-photo-policy.mjs';

const photo = { sha256: 'a'.repeat(64), sourceUrl: 'https://example.org/bridge' };
const checked = {
  id: '9007199254740993',
  originalSha256: photo.sha256,
  sourceUrl: photo.sourceUrl,
  rightsCheckedAt: '2026-12-01T00:00:00Z',
  blockedAt: null,
};
const pending = { ...checked, id: '2', rightsCheckedAt: null };
const blocked = { ...pending, blockedAt: '2026-12-02T00:00:00Z' };

test('차단 사본이 하나라도 있으면 순서와 재검수 여부에 관계없이 중단함', () => {
  const reviewed = { ...blocked, rightsCheckedAt: '2026-12-03T00:00:00Z' };
  for (const assets of [[blocked], [checked, blocked], [blocked, checked], [reviewed, checked]]) {
    assert.throws(() => selectKyotoPhotoId(photo, assets), /차단/);
  }
  assert.equal(selectKyotoPhotoId(photo, [{ ...reviewed, blockedAt: null }]), reviewed.id);
});

test('원문 주소가 바뀌어도 원본 해시가 같으면 같은 사진임', () => {
  const sourceUrl = 'https://example.org/moved';
  assert.throws(() => selectKyotoPhotoId(photo, [{ ...blocked, sourceUrl }]), /차단/);
  assert.equal(selectKyotoPhotoId(photo, [{ ...checked, sourceUrl }]), checked.id);
});

test('원본 해시가 NULL인 구형 사진만 원문 주소로 대조함', () => {
  const legacy = { ...blocked, originalSha256: null };
  assert.throws(() => selectKyotoPhotoId(photo, [legacy, checked]), /차단/);
  assert.equal(selectKyotoPhotoId(photo, [{ ...checked, originalSha256: null }]), checked.id);
  assert.equal(
    selectKyotoPhotoId(photo, [{ ...legacy, sourceUrl: 'https://example.org/other' }]),
    null,
  );
});

test('일치하는 사진이 미확인뿐이면 중단하고 확인된 사본이 있으면 그 ID를 재사용함', () => {
  assert.throws(() => selectKyotoPhotoId(photo, [pending]), /권리/);
  assert.equal(selectKyotoPhotoId(photo, [pending, checked]), checked.id);
});

test('일치하는 사진이 없을 때만 신규 등록하며 무관한 차단 사진은 제외함', () => {
  const other = { ...blocked, originalSha256: 'b'.repeat(64) };
  assert.equal(selectKyotoPhotoId(photo, []), null);
  assert.equal(selectKyotoPhotoId(photo, [other]), null);
  assert.equal(selectKyotoPhotoId(photo, [other, checked]), checked.id);
});

test('게시 직전 다른 사본 차단, 선택 ID 교체·누락, 권리 미확인을 다시 검사함', () => {
  const recheck = (assets) => selectKyotoPhotoId(photo, assets, checked.id);
  assert.equal(recheck([checked]), checked.id);
  assert.throws(() => recheck([checked, blocked]), /차단/);
  assert.throws(() => recheck([{ ...checked, id: '9007199254740992' }]), /변경/);
  assert.throws(() => recheck([]), /변경/);
  assert.throws(() => recheck([{ ...checked, rightsCheckedAt: null }]), /권리/);
});

test('다른 사본이 먼저 검수돼도 초안에 넣은 사진의 ID와 권리를 기준으로 재확인함', () => {
  const selectedId = selectKyotoPhotoId(photo, [pending, checked]);
  const reviewed = { ...pending, rightsCheckedAt: checked.rightsCheckedAt };
  assert.equal(selectKyotoPhotoId(photo, [reviewed, checked], selectedId), checked.id);
  const revoked = { ...checked, rightsCheckedAt: null };
  assert.throws(() => selectKyotoPhotoId(photo, [reviewed, revoked], selectedId), /권리/);
});
