import React, { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Badge, Empty, Field } from './AdminFields';
import AdminDraftEditor from './AdminDraftEditor';
import AdminCityCreate from './AdminCityCreate';
import AdminSafetyEditor from './AdminSafetyEditor';
import CityDetail from './CityDetail';
import CityAudit from './CityAudit';
import { safeLink } from '../publicApi';
import { locationLabel } from './cityCreation';
import { draftName, loadCityList } from './cityList';

const visibilityNames = { PUBLIC: '공개', PREPARING: '준비 중', HIDDEN: '비공개' };
const cityName = (city) => city.nameKo || city.nameEn || '이름 미등록';

function SafetyQueue({ api, onOpen, onUnauthorized, active }) {
  const [items, setItems] = useState(null);
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    if (!active) return;
    const controller = new AbortController();
    setError('');
    api
      .safetyChecks(controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) setItems(data.items);
      })
      .catch((failure) => {
        if (controller.signal.aborted) return;
        if (failure.status === 401) onUnauthorized(failure);
        else setError(failure.message);
      });
    return () => controller.abort();
  }, [api, onUnauthorized, attempt, active]);
  return (
    <section className="adm-card adm-safety-queue">
      <h2>안전정보 재검토 {items && `· ${items.length}건`}</h2>
      {error ? (
        <p role="alert">{error}</p>
      ) : items === null ? (
        <p role="status">출처 점검 결과를 불러오고 있어요.</p>
      ) : (
        !items.length && <p>현재 재검토할 출처가 없어요.</p>
      )}
      {items?.map((item) => (
        <article key={[item.sourceDocumentId, item.cityId, item.countryCode].join('-')}>
          <div>
            <strong className="adm-check-reason">
              {item.cityId ? (item.cityName || '이름 미등록') + ' · #' + item.cityId : '일본 전국'}{' '}
              ·{' '}
              {
                {
                  FAILED: '원문 확인 실패',
                  CHANGED: '원문 변경 감지',
                  DUE: '예정 종료 시각 경과 · 종료 여부 확인 필요',
                }[item.outcome]
              }
            </strong>
            <a href={safeLink(item.url)} target="_blank" rel="noreferrer">
              {item.title} ↗
            </a>
            <small>
              원문 점검{' '}
              <time dateTime={item.checkedAt}>
                {new Date(item.checkedAt).toLocaleString('ko-KR', {
                  dateStyle: 'medium',
                  timeStyle: 'short',
                })}
              </time>
            </small>
          </div>
          <button
            aria-label={
              (item.cityId ? (item.cityName || '도시') + ' #' + item.cityId : '일본 전국') +
              ' 안전정보 검토'
            }
            onClick={() => onOpen(item.cityId || 'JP', 'safety')}
          >
            {item.cityId ? '도시' : '일본 전국'} 안전정보 검토
          </button>
        </article>
      ))}
      <div className="adm-actions">
        <button onClick={() => setAttempt((v) => v + 1)}>점검 결과 새로고침</button>
        <button onClick={() => onOpen('JP', 'safety')}>일본 전국 안전정보 검토·게시</button>
      </div>
    </section>
  );
}

function focusListTarget(target, scroll) {
  if (!target) return;
  if (scroll != null) window.scrollTo(0, scroll);
  target.focus({ preventScroll: true });
  const rect = target.getBoundingClientRect();
  const header = document.querySelector('.admin-api-app .adm-header');
  const top = header?.getBoundingClientRect().bottom || 0;
  if (rect.top < Math.max(0, top) || rect.bottom > window.innerHeight)
    target.scrollIntoView({ block: 'center' });
}

function CityList({ api, query, onSelect, onUnauthorized, returnTo, listScroll }) {
  const [request, setRequest] = useState({});
  const [result, setResult] = useState(null);
  const loadedPages = useRef(1);
  const heading = useRef(null);
  const more = useRef(null);
  const busy = result?.query !== query || result.request !== request;
  const error = !busy && result.error;
  // 갱신 중이거나 실패한 경우 이전 공개 상태와 삭제됐을 수 있는 행을 노출하지 않음.
  const previous = request.page?.query === query ? request.page : null;
  const page = busy || error ? previous : result.page;
  const items = page?.items ?? [];
  useEffect(() => {
    const controller = new AbortController();
    const timeout = setTimeout(() => {
      controller.abort();
      setResult({ query, request, error: '도시 목록 조회가 지연되고 있어요. 다시 시도해주세요.' });
    }, 30000);
    loadCityList(api, query, previous ?? { pages: loadedPages.current }, controller.signal)
      .then((data) => {
        if (controller.signal.aborted) return;
        loadedPages.current = data.pages;
        setResult({ query, request, page: data });
      })
      .catch((failure) => {
        if (controller.signal.aborted) return;
        if (failure.status === 401) onUnauthorized(failure);
        else setResult({ query, request, error: '도시 목록을 불러오지 못했어요.' });
      })
      .finally(() => clearTimeout(timeout));
    return () => {
      clearTimeout(timeout);
      controller.abort();
    };
  }, [api, query, request, previous, onUnauthorized]);

  useLayoutEffect(() => {
    if (busy || error) return;
    // 응답을 기다리며 검색 등 다른 곳으로 이동했다면 초점을 빼앗지 않음.
    if (previous) {
      if (document.activeElement === more.current || document.activeElement === document.body) {
        const id = page.firstAdded || page.items.at(-1)?.id;
        focusListTarget(document.getElementById(`admin-city-${id}`));
      }
    } else if (document.activeElement === heading.current && returnTo) {
      focusListTarget(document.getElementById(`admin-city-${returnTo}`), listScroll);
    }
  }, [busy, error, page, previous, returnTo, listScroll]);

  return (
    <section className="adm-card" aria-label="도시 목록" aria-busy={busy}>
      <div className="adm-api-list-heading">
        <h2 id="admin-city-heading" ref={heading} tabIndex={-1}>
          등록된 도시
        </h2>
        {page && <span>불러온 도시 {items.length}개</span>}
      </div>
      {items.length > 0 && (
        <ul className="adm-api-cities">
          {items.map((city) => {
            const draft = draftName(city);
            return (
              <li key={city.id}>
                <button id={`admin-city-${city.id}`} onClick={() => onSelect(city.id)}>
                  <span className="adm-api-city-name">
                    <strong>{cityName(city)}</strong>
                    {draft && <span className="adm-api-draft-name">초안명 · {draft}</span>}
                    <span>
                      {city.nameEn || '영문명 미등록'} · {city.country.nameKo} · #{city.id} ·{' '}
                      {locationLabel(city)}
                    </span>
                  </span>
                  <Badge tone={city.visibility === 'PUBLIC' ? 'green' : ''}>
                    {visibilityNames[city.visibility]}
                  </Badge>
                  <span aria-hidden="true">→</span>
                </button>
              </li>
            );
          })}
        </ul>
      )}
      {busy && <p role="status">도시를 불러오는 중이에요.</p>}
      {error && (
        <div role="alert" className="adm-message error">
          <span>{error}</span>
        </div>
      )}
      {!busy && !error && items.length === 0 && (
        <Empty title="조회된 도시가 없어요">검색어와 공개 상태를 바꿔서 다시 확인해주세요.</Empty>
      )}
      {(error || page?.nextCursor) && (
        <button
          ref={more}
          className="adm-api-more"
          aria-disabled={busy}
          onClick={() => {
            if (busy) return;
            if (!page) focusListTarget(heading.current);
            setRequest({ page });
          }}
        >
          {error ? '다시 시도' : '도시 더 보기'}
        </button>
      )}
    </section>
  );
}

export default function AdminCityBrowser({
  api,
  onUnauthorized,
  adminId,
  onGuardChange,
  homeRequest,
}) {
  const [search, setSearch] = useState('');
  const [visibility, setVisibility] = useState('');
  const [query, setQuery] = useState({ q: '', visibility: '', revision: 0 });
  const [selectedId, setSelectedId] = useState(null);
  const [creating, setCreating] = useState(false);
  const [created, setCreated] = useState(null);
  const addButton = useRef(null);
  const auditButton = useRef(null);
  const [historyOpen, setHistoryOpen] = useState(false);
  const [resetList, setResetList] = useState(0);
  const inList = !historyOpen && !creating && !selectedId;
  const [initialMode, setInitialMode] = useState(null);
  const [returnTo, setReturnTo] = useState(null);
  // 목록은 상세 조회 중에도 유지해 다음 페이지·검색 조건·스크롤을 잃지 않음.
  const [listScroll, setListScroll] = useState(0);
  function select(id, mode = null) {
    setInitialMode(mode);
    setListScroll(window.scrollY);
    setSelectedId(id);
    setReturnTo(id);
    window.scrollTo(0, 0);
  }
  function back() {
    setHistoryOpen(false);
    setCreated(null);
    setSelectedId(null);
    setQuery((value) => ({ ...value, revision: value.revision + 1 }));
  }
  useEffect(() => {
    if (homeRequest) {
      setHistoryOpen(false);
      setCreating(false);
      setCreated(null);
      setSelectedId(null);
      setQuery((value) => ({ ...value, revision: value.revision + 1 }));
    }
  }, [homeRequest]);
  useLayoutEffect(() => {
    if (inList && returnTo) {
      const target =
        returnTo === 'history'
          ? auditButton.current
          : returnTo === 'add' || returnTo === 'JP'
            ? addButton.current
            : document.getElementById('admin-city-heading');
      focusListTarget(target, listScroll);
    }
  }, [inList, returnTo, listScroll]);
  return (
    <>
      {creating && (
        <AdminCityCreate
          api={api}
          onGuardChange={onGuardChange}
          onUnauthorized={onUnauthorized}
          onCancel={() => setCreating(false)}
          onExisting={(id) => {
            setCreating(false);
            select(id);
          }}
          onCreated={(city) => {
            setCreating(false);
            setSearch('');
            setVisibility('');
            setQuery({ q: '', visibility: '', revision: 0 });
            setCreated(city);
            select(city.id);
            setListScroll(0);
          }}
        />
      )}
      {historyOpen && <CityAudit api={api} onBack={back} onUnauthorized={onUnauthorized} />}
      <div hidden={!inList}>
        <div className="adm-page-heading adm-city-heading">
          <div>
            <span className="adm-eyebrow">CITY MANAGEMENT</span>
            <h1>도시 관리</h1>
          </div>
          <div className="adm-actions">
            <button
              type="button"
              ref={auditButton}
              onClick={() => {
                setReturnTo('history');
                setListScroll(window.scrollY);
                setHistoryOpen(true);
                window.scrollTo(0, 0);
              }}
            >
              전체 변경 이력
            </button>
            <button
              type="button"
              className="adm-primary"
              ref={addButton}
              onClick={() => {
                setReturnTo('add');
                setListScroll(window.scrollY);
                setCreating(true);
                window.scrollTo(0, 0);
              }}
            >
              <span aria-hidden="true">＋</span> 도시 추가
            </button>
          </div>
        </div>
        <p className="adm-hint">입력이나 클릭 없이 1시간이 지나면 로그인이 만료돼요.</p>
        <SafetyQueue active={inList} api={api} onOpen={select} onUnauthorized={onUnauthorized} />
        <form
          className="adm-api-filters"
          role="search"
          onSubmit={(event) => {
            event.preventDefault();
            setQuery((value) => ({ q: search.trim(), visibility, revision: value.revision + 1 }));
            setReturnTo(null);
          }}
        >
          <Field label="도시 검색">
            <input
              type="search"
              maxLength={100}
              placeholder="도시명 또는 국가명"
              value={search}
              onChange={(event) => setSearch(event.target.value)}
            />
          </Field>
          <Field label="공개 상태">
            <select
              value={visibility}
              onChange={(event) => {
                setVisibility(event.target.value);
                setQuery((value) => ({
                  q: search.trim(),
                  visibility: event.target.value,
                  revision: value.revision + 1,
                }));
                setReturnTo(null);
              }}
            >
              <option value="">전체</option>
              <option value="PUBLIC">공개</option>
              <option value="PREPARING">준비 중</option>
              <option value="HIDDEN">비공개</option>
            </select>
          </Field>
          <button className="adm-primary" type="submit">
            검색
          </button>
        </form>
        <CityList
          key={JSON.stringify([query.q, query.visibility, resetList])}
          api={api}
          query={query}
          onSelect={select}
          returnTo={returnTo}
          listScroll={listScroll}
          onUnauthorized={onUnauthorized}
        />
      </div>
      {selectedId === 'JP' && (
        <AdminSafetyEditor
          api={api}
          label="일본 전국"
          country
          onClose={back}
          onUnauthorized={onUnauthorized}
          onGuardChange={onGuardChange}
        />
      )}
      {created && (
        <AdminDraftEditor
          justCreated
          api={api}
          city={created}
          adminId={adminId}
          onGuardChange={onGuardChange}
          onClose={back}
        />
      )}
      {!created && selectedId && selectedId !== 'JP' && (
        <CityDetail
          key={selectedId}
          api={api}
          id={selectedId}
          onBack={back}
          onVisibilityChange={(next) => {
            if (!next || (query.visibility && query.visibility !== next)) {
              //  삭제됐거나 필터에서 빠질 행이 조회 실패 뒤에도 다시 보이지 않게 함.
              setReturnTo('add');
              setListScroll(0);
              setResetList((value) => value + 1);
            } else {
              setQuery((value) => ({ ...value, revision: value.revision + 1 }));
            }
          }}
          onUnauthorized={onUnauthorized}
          adminId={adminId}
          initialMode={initialMode}
          onGuardChange={onGuardChange}
        />
      )}
    </>
  );
}
