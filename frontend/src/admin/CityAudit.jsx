import React, { useEffect, useRef, useState } from 'react';
import { Field } from './AdminFields';
import { actionName, auditChanges, auditTime, isCityNumber } from './auditModel.js';
import './city-audit.css';

function Changes({ api, event, onUnauthorized, onClose, trigger }) {
  const [detail, setDetail] = useState(null);
  const [attempt, setAttempt] = useState(0);
  const [error, setError] = useState('');
  const heading = useRef(null);
  useEffect(() => {
    const controller = new AbortController();
    api
      .auditEvent(event.id, controller.signal)
      .then((data) => {
        if (controller.signal.aborted) return;
        if (
          data.id !== event.id ||
          data.cityRefId !== event.cityRefId ||
          data.action !== event.action
        )
          throw new Error();
        setDetail({ before: !!data.beforeData, after: !!data.afterData, rows: auditChanges(data) });
      })
      .catch((failure) => {
        if (controller.signal.aborted) return;
        if (failure.status === 401) onUnauthorized(failure);
        else
          setError(
            failure.status === 404 ? '이 기록을 찾을 수 없어요.' : '변경 내용을 불러오지 못했어요.',
          );
      });
    return () => controller.abort();
  }, [api, event, attempt, onUnauthorized]);

  const comparing = detail?.before && detail?.after;
  useEffect(() => {
    if (!detail && !error) return;
    const title = heading.current;
    // 응답을 기다리면서 다른 항목으로 이동했다면 읽던 위치를 유지함.
    if (document.activeElement !== trigger.current && document.activeElement !== title) return;
    if (window.matchMedia('(max-height: 540px)').matches) {
      title.scrollIntoView({ block: 'start' });
    } else if (window.matchMedia('(max-width: 560px)').matches) {
      trigger.current.scrollIntoView({ block: 'start' });
    }
  }, [detail, error, trigger]);
  return (
    <div className="adm-audit-detail">
      <h3 ref={heading} tabIndex={-1}>
        {comparing
          ? '변경 전후 비교'
          : detail?.before
            ? '변경 전 기록'
            : detail?.after
              ? '변경 후 기록'
              : '변경 내용'}{' '}
        · 이력 #{event.id}
      </h3>
      {error ? (
        <div role="alert">
          <p>{error}</p>
          <button
            type="button"
            onClick={() => {
              heading.current.focus();
              setError('');
              setAttempt((value) => value + 1);
            }}
          >
            다시 시도
          </button>
        </div>
      ) : !detail ? (
        <p role="status">변경 내용을 불러오고 있어요.</p>
      ) : !detail.rows.length ? (
        <p>화면에 표시할 주요 변경 사항이 없어요.</p>
      ) : (
        <dl>
          {detail.rows.map(({ label, before, after }) => (
            <div key={label}>
              <dt>{label}</dt>
              {detail.before && (
                <dd>
                  {comparing && <span>변경 전</span>}
                  {before ?? '없음'}
                </dd>
              )}
              {detail.after && (
                <dd>
                  {comparing && <span>변경 후</span>}
                  {after ?? '없음'}
                </dd>
              )}
            </div>
          ))}
        </dl>
      )}
      <button type="button" onClick={onClose}>
        상세 닫기
      </button>
    </div>
  );
}

function AuditRow({ api, event, cityLabel, onUnauthorized, open, onToggle }) {
  const trigger = useRef(null);
  useEffect(() => {
    if (open) trigger.current.scrollIntoView({ block: 'start' });
  }, [open]);
  function close() {
    onToggle();
    trigger.current.focus();
    trigger.current.scrollIntoView({ block: 'nearest' });
  }
  return (
    <li
      onKeyDown={(e) => {
        if (open && e.key === 'Escape') {
          e.stopPropagation();
          close();
        }
      }}
    >
      <button
        type="button"
        ref={trigger}
        className="adm-audit-event"
        aria-expanded={open}
        aria-controls={`audit-detail-${event.id}`}
        onClick={onToggle}
      >
        <strong>
          {event.cityName || cityLabel || '도시'} #{event.cityRefId}
        </strong>
        <span className={event.action === 'DELETE' ? 'adm-danger-text' : ''}>
          {actionName(event.action)}
        </span>
        <span>작업자 {event.actor.displayName}</span>
        <time dateTime={event.occurredAt}>{auditTime(event.occurredAt)}</time>
        <span>{open ? '접기 ↑' : '상세 ↓'}</span>
      </button>
      <div id={`audit-detail-${event.id}`}>
        {open && (
          <Changes
            api={api}
            event={event}
            onUnauthorized={onUnauthorized}
            onClose={close}
            trigger={trigger}
          />
        )}
      </div>
    </li>
  );
}

function AuditList({ api, filter, cityLabel, onUnauthorized, focusResults }) {
  const [events, setEvents] = useState([]);
  const [selected, setSelected] = useState(null);
  const [nextCursor, setNextCursor] = useState(null);
  const [request, setRequest] = useState({ cursor: null });
  const [status, setStatus] = useState('loading');
  const list = useRef(null);
  const results = useRef(null);
  useEffect(() => {
    if (focusResults) {
      results.current.focus({ preventScroll: true });
      results.current.scrollIntoView({ block: 'start' });
    }
  }, [focusResults]);
  const focusIndex = useRef(null);
  useEffect(() => {
    const controller = new AbortController();
    api
      .cityAudit(filter, request.cursor, controller.signal)
      .then(({ items, nextCursor }) => {
        if (controller.signal.aborted) return;
        if (
          !Array.isArray(items) ||
          items.some(
            (item) =>
              !isCityNumber(item.id) ||
              !isCityNumber(item.cityRefId) ||
              (filter && item.cityRefId !== filter) ||
              typeof item.actor?.displayName !== 'string' ||
              (item.cityName != null && typeof item.cityName !== 'string') ||
              !auditTime(item.occurredAt),
          )
        )
          throw new Error();
        setEvents((previous) => (request.cursor ? [...previous, ...items] : items));
        setNextCursor(items.length ? nextCursor : null);
        setStatus('ready');
      })
      .catch((failure) => {
        if (controller.signal.aborted) return;
        if (failure.status === 401) onUnauthorized(failure);
        else setStatus('error');
      });
    return () => controller.abort();
  }, [api, filter, request, onUnauthorized]);

  useEffect(() => {
    if (status === 'ready' && focusIndex.current !== null) {
      const first = list.current.children[focusIndex.current];
      first?.querySelector('button').focus();
      focusIndex.current = null;
    }
  }, [status]);

  function loadMore() {
    focusIndex.current = events.length;
    setStatus('loading');
    setRequest({ cursor: nextCursor });
  }

  return (
    <>
      <div className="adm-audit-summary" role="status" ref={results} tabIndex={-1}>
        <strong>
          {filter ? `도시 #${filter}` : '전체 도시'} · {events.length}건 표시
        </strong>
        <span>최신순 · 한국 시간</span>
      </div>
      <ol ref={list}>
        {events.map((event) => (
          <AuditRow
            key={event.id}
            api={api}
            event={event}
            cityLabel={cityLabel}
            onUnauthorized={onUnauthorized}
            open={event.id === selected}
            onToggle={() => setSelected(selected === event.id ? null : event.id)}
          />
        ))}
      </ol>
      {status === 'loading' && <p role="status">이력을 불러오고 있어요.</p>}
      {status === 'error' && <p role="alert">이력을 불러오지 못했어요.</p>}
      {status === 'ready' && !events.length && <p role="status">표시할 변경 이력이 없어요.</p>}
      {(status === 'error' || nextCursor) && (
        <button type="button" disabled={status === 'loading'} onClick={loadMore}>
          {status === 'error' ? '다시 시도' : '이력 더 보기'}
        </button>
      )}
    </>
  );
}

export default function CityAudit({ api, cityId = null, cityLabel = '', onBack, onUnauthorized }) {
  const heading = useRef(null);
  const number = useRef(null);
  const [input, setInput] = useState('');
  const [invalid, setInvalid] = useState(false);
  const [query, setQuery] = useState({ number: null, version: 0 });
  const filter = cityId || query.number;
  useEffect(() => {
    heading.current.focus();
  }, [cityId]);

  function search(value) {
    if (value && !isCityNumber(value)) {
      setInvalid(true);
      number.current.focus();
      return;
    }
    setInvalid(false);
    setInput(value);
    setQuery((previous) => ({ number: value || null, version: previous.version + 1 }));
  }
  return (
    <section className="adm-card adm-audit" aria-labelledby="audit-heading">
      <button type="button" onClick={onBack}>
        {cityId ? '← 도시 정보로' : '← 도시 목록으로'}
      </button>
      <h2 id="audit-heading" ref={heading} tabIndex={-1}>
        {cityId ? `${cityLabel || '도시'} #${cityId} 변경 이력` : '전체 변경 이력'}
      </h2>
      {!cityId && (
        <>
          <p>
            도시 번호로 삭제된 도시의 이력도 찾을 수 있어요. 도시명은 현재 이름이나 삭제 당시
            이름으로 표시해요.
          </p>
          <form
            role="search"
            onSubmit={(event) => {
              event.preventDefault();
              search(input.trim());
            }}
          >
            <Field label="도시 번호">
              <input
                ref={number}
                inputMode="numeric"
                placeholder="예) 42"
                value={input}
                aria-invalid={invalid}
                aria-describedby={invalid ? 'audit-filter-error' : undefined}
                onChange={(event) => {
                  setInput(event.target.value);
                  setInvalid(false);
                }}
              />
            </Field>
            <button type="submit" className="adm-primary">
              조회
            </button>
            {filter && (
              <button type="button" onClick={() => search('')}>
                필터 해제
              </button>
            )}
          </form>
          {invalid && (
            <p id="audit-filter-error" role="alert">
              도시 번호를 확인해 주세요. #과 앞자리 0을 빼고 숫자만 입력해 주세요.
            </p>
          )}
        </>
      )}
      <AuditList
        key={`${filter}:${query.version}`}
        focusResults={query.version > 0}
        api={api}
        filter={filter}
        cityLabel={cityLabel}
        onUnauthorized={onUnauthorized}
      />
    </section>
  );
}
