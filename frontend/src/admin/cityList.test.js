import test from 'node:test';
import assert from 'node:assert/strict';
import { draftName, loadCityList } from './cityList.js';

const query = { q: '목록도시', visibility: 'PUBLIC', revision: 1 };
const signal = new AbortController().signal;
const city = (id, visibility = 'PUBLIC') => ({ id, visibility });

test('게시 도시에서 달라진 한글·영문 초안명만 표시한다', () => {
  const base = { nameKo: '기존', nameEn: 'Old', draftNameKo: '신규', draftNameEn: 'New' };
  assert.equal(draftName(base), '');
  const published = { ...base, publishedRevisionId: '1' };
  assert.equal(draftName(published), '신규 · New');
  assert.equal(draftName({ ...published, draftNameKo: '기존' }), 'New');
  assert.equal(draftName({ ...published, draftNameEn: 'Old' }), '신규');
  assert.equal(draftName({ ...published, draftNameKo: null, draftNameEn: ' ' }), '');
});

test('더 보기에서 겹치는 행은 갱신하고 첫 새 행을 초점 대상으로 고른다', async () => {
  const current = { ...query, visibility: '' };
  const previous = { query: current, items: [city('1')], nextCursor: 'next', pages: 1 };
  const api = {
    async cities({ cursor }) {
      assert.equal(cursor, 'next');
      return { items: [city('1', 'HIDDEN'), city('2'), city('3')], nextCursor: null };
    },
  };
  const result = await loadCityList(api, current, previous, signal);
  assert.equal(result.firstAdded, '2');
  assert.equal(result.pages, 2);
  assert.deepEqual(result.items, [city('1', 'HIDDEN'), city('2'), city('3')]);
});

test('이력 복귀 시 기존 검색 조건과 페이지 수만 유지하고 새 커서로 다시 조회한다', async () => {
  const calls = [];
  const previous = { query, items: [city('1'), city('2')], pages: 2, nextCursor: 'old' };
  const api = {
    async cities({ q, visibility, cursor }) {
      calls.push([q, visibility, cursor]);
      return cursor
        ? { items: [city('4')], nextCursor: 'more' }
        : { items: [city('2'), city('3')], nextCursor: 'fresh' };
    },
  };
  const result = await loadCityList(api, { ...query, revision: 2 }, previous, signal);
  assert.deepEqual(calls, [
    ['목록도시', 'PUBLIC', null],
    ['목록도시', 'PUBLIC', 'fresh'],
  ]);
  assert.deepEqual(result.items, [city('2'), city('3'), city('4')]);
  assert.equal(result.firstAdded, null);
  assert.equal(result.nextCursor, 'more');
});

test('갱신 두 번째 페이지 실패는 부분 결과를 반환하지 않고 재시도 시 삭제·공개 상태를 반영한다', async () => {
  const previous = { query, items: [city('1'), city('2')], pages: 2 };
  const refresh = { ...query, visibility: '' };
  let retry = false;
  const api = {
    async cities({ cursor }) {
      if (cursor) throw new Error('offline');
      return { items: [city('1', 'HIDDEN')], nextCursor: retry ? null : 'next' };
    },
  };
  await assert.rejects(loadCityList(api, refresh, previous, signal), /offline/);
  retry = true;
  const result = await loadCityList(api, refresh, previous, signal);
  assert.deepEqual(result.items, [city('1', 'HIDDEN')]);
  assert.equal(result.pages, 1);
});

test('취소 후 늦게 도착한 응답으로 다음 페이지를 요청하지 않는다', async () => {
  const controller = new AbortController();
  let calls = 0;
  const api = {
    async cities() {
      calls++;
      controller.abort();
      return { items: [city('1')], nextCursor: 'next' };
    },
  };
  await assert.rejects(loadCityList(api, query, { pages: 2 }, controller.signal), {
    name: 'AbortError',
  });
  assert.equal(calls, 1);
});
