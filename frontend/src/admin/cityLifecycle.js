import { AdminApiError } from './adminApi.js';

const pending = new WeakSet();

function classify(error, writing, cancelled, action) {
  const { status, code } = error;
  if (writing && (!status || status >= 500 || status === 408))
    return [
      'unknown',
      '처리 결과를 확인하지 못했어요. 다시 실행하기 전에 도시 상태와 이력을 확인해주세요.',
    ];
  if (cancelled && !writing) return ['failed', '작업을 취소했어요.'];
  if (status === 401 || status === 403) return ['auth', error.message];
  if (status === 404) return ['missing', error.message];
  if (code?.startsWith('EDIT_LOCK_')) return ['locked', error.message];
  if (status === 412 || code === 'DRAFT_VERSION_MISMATCH' || code === 'RESOURCE_VERSION_MISMATCH')
    return ['changed', '도시 또는 초안이 변경됐어요. 최신 내용을 확인해주세요.'];
  if (code === 'PREPARING_REQUIRES_REVISION' && action === 'DISCARD')
    return ['failed', '먼저 도시를 비공개로 전환해주세요.'];
  return ['failed', error instanceof AdminApiError ? error.message : '요청을 완료하지 못했어요.'];
}

function checkActive(signal) {
  if (signal?.aborted) throw new AdminApiError(0, 'ACTION_CANCELLED', '작업을 취소했어요.');
}

function changed() {
  return new AdminApiError(412, 'RESOURCE_VERSION_MISMATCH', '도시 상태가 변경됐어요.');
}

// 상세 화면의 30초 제한 안에서 발급 대기와 회수를 각각 끝냄.
async function waitForLock(request, ms) {
  let timer;
  try {
    return await Promise.race([
      request,
      new Promise((_, reject) => {
        timer = setTimeout(() => {
          reject(new AdminApiError(408, 'LOCK_TIMEOUT', '편집권 응답이 늦어 작업을 중단했어요.'));
        }, ms);
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
}

function leaseToken(lease, id, adminId, instance) {
  if (
    lease?.cityId !== id ||
    (adminId && (lease.owner?.id !== adminId || lease.editorInstanceId !== instance)) ||
    typeof lease.leaseToken !== 'string' ||
    !lease.leaseToken.trim()
  )
    throw new AdminApiError(502, 'INVALID_RESPONSE', '편집권 발급 결과를 확인하지 못했어요.');
  return lease.leaseToken;
}

async function acquire(api, id, adminId, signal) {
  const instance = crypto.randomUUID();
  const guard = new AbortController();
  const cancel = () => guard.abort();
  signal?.addEventListener('abort', cancel, { once: true });
  let request;
  let timedOut = false;
  let recovered = false;
  try {
    request = api.acquireLock(id, instance, guard.signal);
    const lease = await waitForLock(request, 12000);
    return leaseToken(lease, id, adminId, instance);
  } catch (error) {
    timedOut = error.code === 'LOCK_TIMEOUT';
    if (timedOut) cancel(); // CSRF 준비 중이면 발급 요청 전송을 막음.
    if (!adminId || (error.status && error.status < 500 && error.status !== 408)) throw error;
    try {
      recovered = await recoverLock(api, id, adminId, instance);
    } catch (failure) {
      failure.releaseFailed = failure.status !== 404 && failure.status !== 409;
      throw failure;
    }
    if (!recovered) throw error;
    throw new AdminApiError(
      503,
      'LOCK_RECOVERED',
      '편집권 발급 응답을 받지 못해 편집권을 반납했어요. 작업은 실행되지 않았어요. 다시 확인해주세요.',
    );
  } finally {
    signal?.removeEventListener('abort', cancel);
    // 회수 조회보다 늦게 발급된 토큰도 반납함. 이미 재개해 교체한 토큰은 쓰지 않음.
    if (timedOut && !recovered && request) {
      request
        .then((late) => api.releaseLock(id, leaseToken(late, id, adminId, instance)))
        .catch(() => {});
    }
  }
}

async function recoverLock(api, id, adminId, instance) {
  // 도시별 조회에는 cityId가 없음. 재개 시 서버에서도 로그인 세션과 기존 UUID를 다시 검사함.
  const view = await waitForLock(api.lock(id), 5000);
  if (view?.isLocked === false) return false;
  if (
    view?.isLocked !== true ||
    (view.cityId !== undefined && view.cityId !== id) ||
    view.owner?.id !== adminId ||
    view.editorInstanceId !== instance
  )
    throw new AdminApiError(409, 'EDIT_LOCK_CHANGED', '현재 편집권이 이 요청과 일치하지 않아요.');
  const next = crypto.randomUUID();
  // 재개 응답이 제한 시간보다 늦어도 반납은 계속함. 도시 작업에는 이 토큰을 사용하지 않음.
  const cleanup = api
    .resumeLock(id, instance, next)
    .then((lease) => api.releaseLock(id, leaseToken(lease, id, adminId, next)));
  await waitForLock(cleanup, 8000);
  return true;
}

// 상세를 처음 열었을 때의 버전과 확인한 작업을 함께 전달함. 확인 전에는 호출하지 않음.
export async function runCityAction(api, snapshot, action, signal, adminId) {
  const { id, draftRevisionId, draftEditVersion, publishedRevisionId } = snapshot?.data ?? {};
  const etag = snapshot?.etag;
  let token;
  let writing = false;
  let deleted = false;
  let failure;
  let releaseFailed = false;
  let started = false;

  try {
    checkActive(signal);
    if (!['HIDDEN', 'PREPARING', 'DELETE', 'DISCARD'].includes(action))
      throw new AdminApiError(400, 'INVALID_ACTION', '변경할 작업을 확인해주세요.');
    if (!id || !/^"[^"\s]+"$/.test(etag)) throw changed();
    if (action === 'DISCARD') {
      if (!draftRevisionId || draftEditVersion == null) throw changed();
      if (!publishedRevisionId)
        throw new AdminApiError(
          409,
          'INITIAL_DRAFT_REQUIRED',
          '게시한 적 없는 도시의 첫 초안은 폐기할 수 없어요.',
        );
    }
    if (pending.has(snapshot))
      throw new AdminApiError(409, 'ACTION_PENDING', '이미 처리 중인 작업이 있어요.');
    pending.add(snapshot);
    started = true;
    token = await acquire(api, id, adminId, signal);
    checkActive(signal);
    const current = await api.cityVersion(id, signal);
    checkActive(signal);
    if (
      current.etag !== etag ||
      current.data.id !== id ||
      current.data.draftRevisionId !== draftRevisionId ||
      current.data.draftEditVersion !== draftEditVersion ||
      current.data.publishedRevisionId !== publishedRevisionId
    )
      throw changed();

    if (action === 'DISCARD') {
      const draft = await api.draft(id, token, signal);
      checkActive(signal);
      if (
        draft?.data?.cityId !== id ||
        draft.data.revisionId !== draftRevisionId ||
        draft.data.editVersion !== draftEditVersion ||
        !/^"[^"\s]+"$/.test(draft.etag)
      )
        throw changed();
      writing = true;
      await api.discardDraft(id, token, draft.etag, signal);
    } else if (action === 'DELETE') {
      writing = true;
      await api.deleteCity(id, token, etag, signal);
      deleted = true;
    } else {
      writing = true;
      await api.changeVisibility(id, token, etag, action, signal);
    }
  } catch (error) {
    releaseFailed = error.releaseFailed === true;
    const cancelled = !writing && signal?.aborted;
    const [kind, message] = classify(error, writing, cancelled, action);
    failure = new AdminApiError(
      cancelled ? 0 : (error.status ?? 0),
      cancelled
        ? 'ACTION_CANCELLED'
        : typeof error.code === 'string'
          ? error.code
          : 'REQUEST_FAILED',
      message,
    );
    failure.kind = kind;
  } finally {
    // 도시 삭제가 성공하면 서버가 잠금도 삭제함. 나머지는 화면을 떠난 후에도 직접 반납함.
    if (token && !deleted) {
      try {
        await waitForLock(api.releaseLock(id, token), 8000);
      } catch (error) {
        releaseFailed = error.status !== 404;
      }
    }
    if (started) pending.delete(snapshot);
  }
  if (failure) {
    failure.releaseFailed = releaseFailed;
    throw failure;
  }
  return { releaseFailed };
}
