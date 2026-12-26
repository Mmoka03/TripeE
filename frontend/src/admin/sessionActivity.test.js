import test from 'node:test';
import assert from 'node:assert/strict';
import {
  createActivityReporter,
  sessionDeadline,
  verifiedSession,
  watchSessionChanges,
} from './sessionActivity.js';

function clock() {
  let time = 0;
  let id = 0;
  const timers = new Map();
  return {
    options: {
      now: () => time,
      schedule: (fn, delay) => {
        timers.set(++id, { at: time + delay, fn });
        return id;
      },
      cancel: (timer) => timers.delete(timer),
    },
    tick(ms) {
      time += ms;
      for (const [key, timer] of timers)
        if (timer.at <= time) {
          timers.delete(key);
          timer.fn();
        }
    },
  };
}

test('첫 활동은 즉시, 연속 입력은 30초에 한 번 마지막 동작을 보고함', () => {
  const timers = clock();
  const sent = [];
  const reporter = createActivityReporter((event) => sent.push(event), timers.options);
  reporter.report('CLICK');
  timers.tick(1_000);
  reporter.report('CLICK');
  reporter.report('INPUT');
  assert.deepEqual(sent, ['CLICK']);
  timers.tick(29_000);
  assert.deepEqual(sent, ['CLICK', 'INPUT']);
});

test('사용자 동작이 없으면 자동 연장하지 않고 화면 종료 시 예약 보고도 취소함', () => {
  const timers = clock();
  const sent = [];
  const reporter = createActivityReporter((event) => sent.push(event), timers.options);
  reporter.report('CLICK');
  timers.tick(3_600_000);
  assert.equal(sent.length, 1);
  reporter.report('INPUT');
  reporter.report('CLICK');
  reporter.dispose();
  timers.tick(60_000);
  assert.deepEqual(sent, ['CLICK', 'INPUT']);
});

test('사용자 PC 시계가 달라도 서버 시각 기준 남은 시간으로 만료를 계산함', () => {
  assert.equal(
    sessionDeadline(
      { serverTime: '2026-11-23T00:00:00Z', idleExpiresAt: '2026-11-23T01:00:00Z' },
      1_000,
    ),
    3_601_000,
  );
  assert.equal(
    sessionDeadline(
      { serverTime: '2026-11-23T01:00:01Z', idleExpiresAt: '2026-11-23T01:00:00Z' },
      1_000,
    ),
    1_000,
  );
});

test('다른 탭은 변경 신호만 받아 서버를 다시 확인하고 구독 종료 후에는 받지 않음', () => {
  const channels = new Set();
  const messages = [];
  class BroadcastChannel {
    constructor() {
      channels.add(this);
    }
    postMessage(value) {
      messages.push(value);
      for (const other of channels) if (other !== this) other.onmessage({ data: value });
    }
    close() {
      channels.delete(this);
    }
  }
  let received = 0;
  const first = watchSessionChanges(() => assert.fail('자기 탭에 전송됨'), { BroadcastChannel });
  const other = watchSessionChanges(() => received++, { BroadcastChannel });
  first.notify();
  other.close();
  first.notify();
  first.close();
  assert.equal(received, 1);
  assert.deepEqual(messages, ['changed', 'changed']);
  assert.equal(channels.size, 0);
});

test('채널이 없는 환경은 저장소에 변경 표식만 잠시 남기고 다른 키와 삭제 이벤트를 무시함', () => {
  const host = new EventTarget();
  const writes = new Map();
  function storage(key, newValue) {
    host.dispatchEvent(Object.assign(new Event('storage'), { key, newValue }));
  }
  host.localStorage = {
    setItem(key, value) {
      writes.set(key, value);
      storage(key, value);
    },
    removeItem(key) {
      writes.delete(key);
      storage(key, null);
    },
  };
  let received = 0;
  const watcher = watchSessionChanges(() => received++, host);
  storage('other', 'changed');
  watcher.notify();
  watcher.notify();
  watcher.close();
  watcher.notify();
  assert.equal(received, 2);
  assert.equal(writes.size, 0);
  host.localStorage = null;
  assert.doesNotThrow(() => watcher.notify());
});

test('같은 계정은 늦게 도착한 활동 시각으로 되돌리지 않고 가려진 상태에서 복귀함', () => {
  const session = { admin: { id: '1' }, lastActivityAt: '2026-11-23T00:02:00Z' };
  const previous = { status: 'checking', session, deadline: 9000 };
  const next = verifiedSession(previous, { ...session, lastActivityAt: '2026-11-23T00:01:00Z' });
  assert.deepEqual(next, { status: 'authenticated', session, deadline: 9000 });
});

test('다른 계정은 활동 시각이 더 이르더라도 기존 계정과 만료 정보를 교체함', () => {
  const previous = {
    status: 'checking',
    session: { admin: { id: '1' }, lastActivityAt: '2026-11-23T00:02:00Z' },
    deadline: 9000,
  };
  const session = {
    admin: { id: '2' },
    lastActivityAt: '2026-11-23T00:01:00Z',
    serverTime: '2026-11-23T00:03:00Z',
    idleExpiresAt: '2026-11-23T01:01:00Z',
  };
  const next = verifiedSession(previous, session, 1000);
  assert.deepEqual(next, { status: 'authenticated', session, deadline: 3481000 });
});
