import test from 'node:test';
import assert from 'node:assert/strict';
import { emptySafetyMessage, guideTabFromHash, safetyPreviewConfig } from './cityGuide.js';

test('안전 탭 직접 링크는 공유 가능하고 시연 링크는 명시된 기준 환경에서만 제공함', () => {
  assert.equal(guideTabFromHash('#safety'), 'safety');
  assert.equal(guideTabFromHash(''), 'experiences');
  assert.equal(
    safetyPreviewConfig('reference', 'http://localhost:5188').exampleUrl,
    'http://localhost:5188/?city=1#safety',
  );
  assert.equal(safetyPreviewConfig(null, 'http://localhost:5188').exampleUrl, null);
  assert.equal(safetyPreviewConfig('reference', 'invalid').exampleUrl, null);
  assert.deepEqual(safetyPreviewConfig('simulation'), { simulation: true, exampleUrl: null });
});
test('공개 공지 0건에서도 미확인·일부 확인·검토 완료를 구분해 표시함', () => {
  assert.match(emptySafetyMessage('UNVERIFIED').short, /미확인/);
  assert.match(emptySafetyMessage('PARTIAL').short, /일부 확인/);
  assert.match(emptySafetyMessage('CHECKED').short, /검토 완료/);
  assert.equal(
    new Set(['UNVERIFIED', 'PARTIAL', 'CHECKED'].map((s) => emptySafetyMessage(s).heading)).size,
    3,
  );
});
