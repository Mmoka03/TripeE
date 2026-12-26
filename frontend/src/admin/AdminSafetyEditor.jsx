import React, { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { publisherTypes, reliabilityStatuses, reviewStates, sourceChannels } from '../safetyLabels';
import { safeLink } from '../publicApi';
import { safetyPublicationProblem, safetyToWrite } from './draftModel';
import AdminSafetyFields, { safetyProblemControl } from './AdminSafetyFields';
import './admin-draft.css';
import './admin-safety.css';

export function SafetySnapshot({ data }) {
  const when = (value) => value && new Date(value).toLocaleString('ko-KR');
  return (
    <section className="adm-safety-snapshot">
      <p>
        {reviewStates[data.reviewState]} ·{' '}
        {data.publishedAt
          ? [when(data.publishedAt), data.publishedBy?.displayName].filter(Boolean).join(' · ')
          : '게시 이력 없음'}
      </p>
      {data.items.map((item, i) => (
        <article key={item.id || i}>
          <h4>
            {item.title} · {reliabilityStatuses[item.reliabilityStatus || 'ACTIVE']}
          </h4>
          <p>{item.body}</p>
          <p>
            {[
              item.originalScopeText,
              item.cityScopeNote,
              when(item.effectiveFrom),
              when(item.effectiveUntil),
            ]
              .filter(Boolean)
              .join(' · ')}
          </p>
          {item.conflictSummary && <p>상충 내용 · {item.conflictSummary}</p>}
          {item.exceptionReason && <p>예외 승인 사유 · {item.exceptionReason}</p>}
          {item.sources.map((s) => (
            <div key={s.sourceDocument.id}>
              <a href={safeLink(s.sourceDocument.url)} target="_blank" rel="noreferrer">
                {s.sourceDocument.title} ↗
              </a>
              <p>
                {[
                  s.sourceDocument.publisher,
                  publisherTypes[s.sourceDocument.publisherType],
                  sourceChannels[s.sourceDocument.channel],
                  when(s.sourceDocument.sourcePublishedAt),
                ]
                  .filter(Boolean)
                  .join(' · ')}
              </p>
              <p>{s.evidenceExcerpt}</p>
              <p>{s.evidenceNote}</p>
              <small>
                {s.checkedAt
                  ? [when(s.checkedAt), s.checkedBy?.displayName].filter(Boolean).join(' · ')
                  : '미확인'}
              </small>
            </div>
          ))}
        </article>
      ))}
    </section>
  );
}

function CitySafetyHistory({ api, cityId, onUnauthorized }) {
  const [page, setPage] = useState(null);
  const [detail, setDetail] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  async function load(eventId) {
    setBusy(true);
    setError('');
    try {
      if (eventId) {
        const event = await api.auditEvent(eventId);
        const snapshot = event.action === 'PUBLISH' ? event.afterData?.safety : event.afterData;
        if (!Array.isArray(snapshot?.items))
          throw new Error('이 게시 기록에 안전정보 상세가 없어요.');
        setDetail(snapshot);
      } else {
        const result = await api.cityAudit(cityId, page?.nextCursor);
        const relevant = result.items.filter((v) =>
          ['PUBLISH', 'SAFETY_PUBLISH'].includes(v.action),
        );
        setPage({ items: [...(page?.items || []), ...relevant], nextCursor: result.nextCursor });
      }
    } catch (failure) {
      if (failure.status === 401) onUnauthorized(failure);
      else setError(failure.message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <details>
      <summary>도시 안전정보 게시 이력</summary>
      {error && <p role="alert">{error}</p>}
      {page?.items.map((event) => (
        <button type="button" key={event.id} disabled={busy} onClick={() => load(event.id)}>
          {new Date(event.occurredAt).toLocaleString('ko-KR')} · {event.actor.displayName} ·{' '}
          {event.action === 'PUBLISH' ? '도시 전체 게시' : '안전정보 게시'}
        </button>
      ))}
      {(!page || page.nextCursor) && (
        <button type="button" disabled={busy} onClick={() => load()}>
          {page ? '이전 기록 더 보기' : '게시 기록 보기'}
        </button>
      )}
      {page && !page.items.length && !page.nextCursor && <p>게시 기록이 없어요.</p>}
      {detail && <SafetySnapshot data={detail} />}
    </details>
  );
}

export default function AdminSafetyEditor({
  api,
  cityId,
  label,
  country,
  onClose,
  onGuardChange,
  onUnauthorized,
}) {
  const [version, setVersion] = useState(null);
  const [form, setForm] = useState(null);
  const [history, setHistory] = useState(null);
  const [busy, setBusy] = useState(false);
  const [needsReview, setNeedsReview] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const [error, setError] = useState('');
  const [feedback, setFeedback] = useState(null);
  const [previousInputs, setPreviousInputs] = useState([]);
  const loadError = useRef(null);
  const message = useRef(null);
  const comparison = useRef(null);
  const running = useRef(false);
  const dirty =
    form && JSON.stringify(safetyToWrite(form)) !== JSON.stringify(safetyToWrite(version.data));
  const comparing = previousInputs.length > 0;
  const pending = dirty || comparing;
  const leave = useCallback(
    () =>
      !running.current &&
      (!pending ||
        window.confirm(
          comparing
            ? '비교용으로 보관한 내 입력과 게시하지 않은 수정 내용을 모두 버리고 나갈까요? 취소하면 문안을 복사할 수 있어요.'
            : '게시하지 않은 안전정보를 버리고 나갈까요?',
        )),
    [pending, comparing],
  );
  useEffect(() => {
    const controller = new AbortController();
    const signal = controller.signal;
    const read = country ? api.countrySafety('JP', signal) : api.safety(cityId, signal);
    read
      .then((result) => {
        if (signal.aborted) return;
        setVersion(result);
        setForm(result.data);
        setNeedsReview(false);
        setHistory(null);
        setError('');
        setFeedback(null);
        if (attempt) comparison.current?.focus();
      })
      .catch((failure) => {
        if (!signal.aborted) {
          if (failure.status === 401) onUnauthorized(failure);
          else setError(failure.message);
        }
      })
      .finally(() => {
        if (!signal.aborted) setBusy(false);
      });
    return () => controller.abort();
  }, [api, country, cityId, attempt, onUnauthorized]);
  useEffect(() => {
    onGuardChange(leave);
    const beforeUnload = (event) => {
      if (pending || running.current) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    window.addEventListener('beforeunload', beforeUnload);
    return () => {
      onGuardChange(() => true);
      window.removeEventListener('beforeunload', beforeUnload);
    };
  }, [leave, pending, onGuardChange]);
  useLayoutEffect(() => {
    const result = error ? loadError.current : message.current;
    if (!result) return;
    const control =
      !error && feedback?.field && safetyProblemControl(result.closest('form'), feedback);
    const target = control && !control.disabled ? control : result;
    target.focus({ preventScroll: true });
    target.scrollIntoView({ block: 'center' });
  }, [feedback, error]);
  async function publish(event) {
    event.preventDefault();
    if (running.current || busy || needsReview || !dirty) return;
    setError('');
    const problem = safetyPublicationProblem(form);
    if (problem) {
      setFeedback(problem);
      return;
    }
    if (
      !window.confirm(
        label +
          ' 안전정보를 검토하고 지금 게시할까요?' +
          (comparing ? ' 게시가 완료되면 비교용으로 보관한 입력이 사라져요.' : ''),
      )
    )
      return;
    running.current = true;
    setBusy(true);
    setFeedback(null);
    try {
      const body = safetyToWrite(form);
      const saved = country
        ? await api.publishCountrySafety('JP', version.etag, body)
        : await api.publishSafety(cityId, version.etag, body);
      setVersion(saved);
      setForm(saved.data);
      setHistory(null);
      setPreviousInputs([]);
      setFeedback({ success: true, message: '안전정보를 게시했어요.' });
    } catch (failure) {
      if (failure.status === 401) onUnauthorized(failure);
      else {
        setFeedback({
          message:
            failure.status >= 500
              ? '게시 결과를 확인하지 못했어요. 최신 게시본과 내 입력을 비교해주세요.'
              : failure.message,
        });
        if (failure.status === 412 || failure.status >= 500) setNeedsReview(true);
      }
    } finally {
      running.current = false;
      setBusy(false);
    }
  }
  async function earlier() {
    if (running.current) return;
    running.current = true;
    setBusy(true);
    setError('');
    try {
      setHistory(await api.countrySafetyRevision('JP', (history || version.data).baseRevisionId));
    } catch (failure) {
      if (failure.status === 401) onUnauthorized(failure);
      else setError(failure.message);
    } finally {
      running.current = false;
      setBusy(false);
    }
  }
  function compareLatest() {
    if (!form || window.confirm('현재 입력을 비교용으로 보관하고 최신 게시본을 다시 불러올까요?')) {
      if (form)
        setPreviousInputs((previous) => (previous[0] === form ? previous : [form, ...previous]));
      setFeedback(null);
      setError('');
      setBusy(true);
      setAttempt((v) => v + 1);
    }
  }
  return (
    <section className="adm-card adm-safety-editor">
      <button
        type="button"
        disabled={busy}
        onClick={() => {
          if (leave()) onClose();
        }}
      >
        ← 돌아가기
      </button>
      <h2>{label} 안전정보</h2>
      <p>
        {country
          ? '원문이 일본 전역에 적용될 때 게시하세요. 일본의 모든 공개 도시에서 함께 보여요.'
          : '도시 초안 편집 중에도 안전정보를 따로 게시할 수 있어요.'}
      </p>
      {error && (
        <p ref={loadError} tabIndex={-1} className="adm-message error" role="alert">
          {error}
        </p>
      )}
      {(!version || (needsReview && !feedback)) && (
        <div>
          {busy || (!version && !error) ? (
            <p role="status">게시본을 불러오고 있어요.</p>
          ) : (
            <button disabled={busy} onClick={compareLatest}>
              최신 게시본 다시 확인
            </button>
          )}
        </div>
      )}
      {comparing && (
        <details className="adm-safety-compare">
          <summary ref={comparison}>다시 불러오기 전 내 입력과 비교</summary>
          <p>
            필요한 문안과 근거를 아래 편집란에 복사하세요. 비교용 입력은 이 화면에서만 보관해요.
          </p>
          {previousInputs.map((input, index) => (
            <div key={previousInputs.length - index}>
              {previousInputs.length > 1 && <h3>내 입력 {previousInputs.length - index}</h3>}
              <SafetySnapshot data={input} />
            </div>
          ))}
          <button
            type="button"
            disabled={busy || needsReview}
            onClick={() => {
              if (
                window.confirm(
                  '비교용으로 보관한 입력을 모두 버릴까요? 아래 편집란은 그대로 유지돼요.',
                )
              )
                setPreviousInputs([]);
            }}
          >
            비교용 입력 버리기
          </button>
        </details>
      )}
      {version && (
        <>
          {!country && (
            <CitySafetyHistory
              key={version.etag}
              api={api}
              cityId={cityId}
              onUnauthorized={onUnauthorized}
            />
          )}
          {country && (
            <details>
              <summary>전국 공지 게시 이력</summary>
              <SafetySnapshot data={history || version.data} />
              {(history || version.data).baseRevisionId && (
                <button type="button" disabled={busy} onClick={earlier}>
                  이전 게시본 보기
                </button>
              )}
              {history && (
                <button type="button" disabled={busy} onClick={() => setHistory(null)}>
                  현재 게시본 보기
                </button>
              )}
            </details>
          )}
          <form onSubmit={publish} className="adm-draft-form">
            <fieldset disabled={busy || needsReview}>
              <AdminSafetyFields
                api={api}
                form={form}
                onChange={(next) => {
                  setFeedback(null);
                  setForm(next);
                }}
                country={country}
              />
            </fieldset>
            {feedback && (
              <p
                ref={message}
                tabIndex={-1}
                className={`adm-message${feedback.success ? '' : ' error'}${feedback.field ? ' adm-safety-problem' : ''}`}
                role={feedback.success ? 'status' : 'alert'}
              >
                {feedback.message}
              </p>
            )}
            {needsReview && feedback && (
              <button type="button" disabled={busy} onClick={compareLatest}>
                최신 게시본 다시 확인
              </button>
            )}
            <button className="adm-primary" disabled={busy || needsReview || !dirty}>
              검토 후 안전정보 게시
            </button>
          </form>
        </>
      )}
    </section>
  );
}
