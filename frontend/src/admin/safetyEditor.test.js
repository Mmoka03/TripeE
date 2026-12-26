import assert from 'node:assert/strict';
import test from 'node:test';
import { safetyPublicationIssue, safetyPublicationProblem } from './draftModel.js';

function item(displayOrder) {
  return {
    kind: 'LOCAL_CAUTION',
    title: '검수용 제목',
    body: '검수용 본문',
    scopeType: 'CITY',
    cityCoverage: 'WHOLE_CITY',
    originalScopeText: '검수시',
    cityScopeNote: '검수시 전체',
    displayOrder,
    sources: [
      {
        sourceDocument: { publisherType: 'GOVERNMENT' },
        reviewAction: 'CONFIRM',
        evidenceNote: '대조한 근거',
      },
    ],
  };
}

test('안전정보의 첫 오류가 있는 항목과 입력란을 구분하고 기존 오류 안내를 유지한다', () => {
  const form = { reviewState: 'UNVERIFIED', items: [item(1), item(2)] };
  assert.equal(safetyPublicationProblem(form).field, 'reviewState');
  form.reviewState = 'PARTIAL';
  const second = form.items[1];
  second.title = '';
  second.displayOrder = 1;
  assert.equal(safetyPublicationProblem(form).index, 1);
  assert.equal(safetyPublicationProblem(form).field, 'title');
  assert.equal(safetyPublicationProblem(form).message, safetyPublicationIssue(form));
  second.title = '둘째';
  assert.equal(safetyPublicationProblem(form).field, 'displayOrder');
  second.displayOrder = 2;
  assert.equal(safetyPublicationProblem(form), null);
});

test('출처 미연결, 근거 누락, 대조 미확인 시 각각 수정할 위치를 안내한다', () => {
  const form = { reviewState: 'PARTIAL', items: [item(1)] };
  const { sources } = form.items[0];
  const original = sources.pop();
  assert.equal(safetyPublicationProblem(form).field, 'sources');
  sources.push({ ...original, reviewAction: 'KEEP' });
  assert.equal(safetyPublicationProblem(form).field, 'reviewAction');
  sources.push({ ...original, evidenceNote: '  ' });
  assert.equal(safetyPublicationProblem(form).sourceIndex, 1);
  assert.equal(safetyPublicationProblem(form).field, 'evidenceNote');
  sources[1].evidenceNote = '다른 근거';
  assert.equal(safetyPublicationProblem(form), null);
});
