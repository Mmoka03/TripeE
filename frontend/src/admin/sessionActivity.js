// 반복 클릭은 묶되 마지막 사용자 동작을 누락하지 않도록 후행 전송함.
// 동작이 없는 동안에는 세션 연장 요청을 만들지 않음.
export function createActivityReporter(
  send,
  { interval = 30_000, now = Date.now, schedule = setTimeout, cancel = clearTimeout } = {},
) {
  let lastSent = -Infinity;
  let pending = null;
  let timer = null;
  function flush() {
    timer = null;
    if (!pending) return;
    const event = pending;
    pending = null;
    lastSent = now();
    send(event);
  }
  return {
    report(event) {
      pending = event;
      if (timer !== null) return;
      const delay = interval - (now() - lastSent);
      if (delay <= 0) flush();
      else timer = schedule(flush, delay);
    },
    dispose() {
      if (timer !== null) cancel(timer);
      timer = null;
      pending = null;
    },
  };
}

export function sessionDeadline(session, now = Date.now()) {
  return now + Math.max(0, Date.parse(session.idleExpiresAt) - Date.parse(session.serverTime));
}

// 다른 탭에는 변경 사실만 알림. 계정·토큰·입력은 보내지 않고 각 탭이 서버에서 다시 확인함.
export function watchSessionChanges(recheck, host = window) {
  const key = 'tripee:admin-session-changed';
  let channel;
  try {
    if (host.BroadcastChannel) channel = new host.BroadcastChannel(key);
  } catch {
    // 개인정보 보호 설정 등에 따라 채널 생성을 거절할 수 있음.
  }
  if (channel) {
    channel.onmessage = recheck;
    return {
      notify: () => channel.postMessage('changed'),
      close: () => channel.close(),
    };
  }

  function storage(event) {
    if (event.key === key && event.newValue === 'changed') recheck();
  }
  host.addEventListener('storage', storage);
  return {
    notify() {
      try {
        host.localStorage.setItem(key, 'changed');
        host.localStorage.removeItem(key);
      } catch {
        // 저장소도 차단된 경우 창 복귀 시 서버에서 확인함.
      }
    },
    close: () => host.removeEventListener('storage', storage),
  };
}

export function verifiedSession(previous, session, now = Date.now()) {
  // 다른 탭 확인 요청과 활동 보고가 엇갈려도 이전 만료 시간으로 되돌리지 않음.
  if (
    previous.session?.admin.id === session.admin.id &&
    Date.parse(previous.session.lastActivityAt) > Date.parse(session.lastActivityAt)
  )
    return { ...previous, status: 'authenticated' };
  return { status: 'authenticated', session, deadline: sessionDeadline(session, now) };
}
