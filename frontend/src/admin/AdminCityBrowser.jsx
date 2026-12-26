import React, { useEffect, useRef, useState } from 'react';
import { Badge, Empty, Field } from './AdminFields';
import AdminDraftEditor from './AdminDraftEditor';
import AdminCityCreate from './AdminCityCreate';
import AdminSafetyEditor from './AdminSafetyEditor';
import PhotoRights from './PhotoRights';
import { safeLink } from '../publicApi';
import { locationLabel } from './cityCreation';

const visibilityNames = { PUBLIC: '공개', PREPARING: '준비 중', HIDDEN: '비공개' };
const cityName = (city) => city.nameKo || city.nameEn || '이름 미등록';

function CityDetail({ api, id, onBack, onUnauthorized, adminId, onGuardChange, initialMode }) {
  const [city, setCity] = useState(null);
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);
  const heading = useRef(null);
  const [editing, setEditing] = useState(initialMode);
  useEffect(() => {
    const controller = new AbortController();
    setError('');
    setCity(null);
    api
      .city(id, controller.signal)
      .then((value) => {
        if (!controller.signal.aborted) setCity(value);
      })
      .catch((failure) => {
        if (controller.signal.aborted) return;
        if (failure.status === 401) onUnauthorized(failure);
        else setError(failure.message);
      });
    return () => controller.abort();
  }, [api, id, attempt, onUnauthorized]);
  useEffect(() => {
    heading.current?.focus();
  }, []);

  if (editing === 'rights' && city)
    return (
      <PhotoRights
        key={adminId + ':' + city.id}
        api={api}
        city={city}
        onBack={() => setEditing(null)}
        onUnauthorized={onUnauthorized}
      />
    );
  if (editing === 'safety' && city)
    return (
      <AdminSafetyEditor
        api={api}
        cityId={id}
        label={cityName(city) + ' · #' + city.id}
        onClose={() => setEditing(null)}
        onGuardChange={onGuardChange}
        onUnauthorized={onUnauthorized}
      />
    );
  if (editing === 'draft' && city)
    return (
      <AdminDraftEditor
        key={adminId + ':' + city.id}
        api={api}
        city={city}
        adminId={adminId}
        onGuardChange={onGuardChange}
        onClose={onBack}
      />
    );
  return (
    <section className="adm-card adm-api-detail" aria-labelledby="city-heading">
      <button type="button" onClick={onBack}>
        ← 도시 목록으로
      </button>
      <h2 id="city-heading" ref={heading} tabIndex={-1}>
        {city ? cityName(city) : '도시 정보'}
      </h2>
      {error ? (
        <div role="alert">
          <p>{error}</p>
          <button onClick={() => setAttempt((value) => value + 1)}>다시 시도</button>
        </div>
      ) : !city ? (
        <p role="status">도시를 불러오는 중이에요.</p>
      ) : (
        <>
          <p className="adm-api-english">
            {city.nameEn || '영문명 미등록'} · #{city.id} · {locationLabel(city)}
          </p>
          <dl className="adm-api-facts">
            <div>
              <dt>국가</dt>
              <dd>
                {city.country.nameKo} · {city.country.nameEn}
              </dd>
            </div>
            <div>
              <dt>공개 상태</dt>
              <dd>
                <Badge tone={city.visibility === 'PUBLIC' ? 'green' : ''}>
                  {visibilityNames[city.visibility]}
                </Badge>
              </dd>
            </div>
            <div>
              <dt>게시본</dt>
              <dd>{city.publishedRevisionId ? '게시본 있음' : '아직 게시하지 않음'}</dd>
            </div>
            <div>
              <dt>수정 초안</dt>
              <dd>{city.draftRevisionId ? '초안 있음' : '초안 없음'}</dd>
            </div>
          </dl>
          {city.visibility === 'PUBLIC' && (
            <a
              className="adm-api-link"
              href={`/?city=${encodeURIComponent(city.id)}`}
              target="_blank"
              rel="noopener noreferrer"
            >
              공개 화면 보기 ↗
            </a>
          )}
          <div className="adm-actions">
            <button className="adm-primary" onClick={() => setEditing('draft')}>
              {city.draftRevisionId ? '초안 이어서 편집' : '수정 초안 만들기'}
            </button>
            <button onClick={() => setEditing('safety')}>도시 안전정보 검토·게시</button>
            <button onClick={() => setEditing('rights')}>사진 권리·공개 관리</button>
          </div>
          <p className="adm-hint">
            문안과 사진 설명을 수정한 뒤 초안 저장 → 게시 전 확인 → 공개 반영 순서로 진행하세요.
          </p>
        </>
      )}
    </section>
  );
}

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

function CityList({ api, query, onSelect, onUnauthorized }) {
  const [items, setItems] = useState([]);
  const [nextCursor, setNextCursor] = useState(null);
  const [request, setRequest] = useState({ cursor: null, attempt: 0 });
  const loadedCount = useRef(0);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState('');
  useEffect(() => {
    const controller = new AbortController();
    setBusy(true);
    setError('');
    // 상세 화면에서 돌아올 때 이전 분량까지 다시 읽고 목록을 한 번에 교체함.
    const cursor = request.query === query ? request.cursor : null;
    async function load() {
      let next = cursor;
      const rows = [];
      do {
        const page = await api.cities({ ...query, cursor: next, signal: controller.signal });
        rows.push(...page.items);
        next = page.nextCursor;
        if (!page.items.length) break;
      } while (!controller.signal.aborted && !cursor && next && rows.length < loadedCount.current);
      return { items: rows, nextCursor: next };
    }
    load()
      .then((page) => {
        if (controller.signal.aborted) return;
        loadedCount.current = (cursor ? loadedCount.current : 0) + page.items.length;
        setItems((previous) =>
          cursor
            ? [...new Map([...previous, ...page.items].map((city) => [city.id, city])).values()]
            : page.items,
        );
        setNextCursor(page.nextCursor);
      })
      .catch((failure) => {
        if (controller.signal.aborted) return;
        if (failure.status === 401) onUnauthorized(failure);
        else setError(failure.message);
      })
      .finally(() => {
        if (!controller.signal.aborted) setBusy(false);
      });
    return () => controller.abort();
  }, [api, query, request, onUnauthorized]);

  return (
    <section className="adm-card" aria-label="도시 목록" aria-busy={busy}>
      <div className="adm-api-list-heading">
        <h2>등록된 도시</h2>
        <span>불러온 도시 {items.length}개</span>
      </div>
      {items.length > 0 && (
        <ul className="adm-api-cities">
          {items.map((city) => (
            <li key={city.id}>
              <button id={`admin-city-${city.id}`} onClick={() => onSelect(city.id)}>
                <span className="adm-api-city-name">
                  <strong>{cityName(city)}</strong>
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
          ))}
        </ul>
      )}
      {busy && <p role="status">도시를 불러오는 중이에요.</p>}
      {error && (
        <div role="alert" className="adm-message error">
          <span>{error}</span>
          <button onClick={() => setRequest((value) => ({ ...value, attempt: value.attempt + 1 }))}>
            다시 시도
          </button>
        </div>
      )}
      {!busy && !error && items.length === 0 && (
        <Empty title="조회된 도시가 없어요">검색어와 공개 상태를 바꿔서 다시 확인해주세요.</Empty>
      )}
      {!busy && !error && nextCursor && (
        <button
          className="adm-api-more"
          onClick={() => setRequest({ query, cursor: nextCursor, attempt: 0 })}
        >
          도시 더 보기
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
    setCreated(null);
    setSelectedId(null);
    setQuery((value) => ({ ...value, revision: value.revision + 1 }));
  }
  useEffect(() => {
    if (homeRequest) {
      setCreating(false);
      setCreated(null);
      setSelectedId(null);
      setQuery((value) => ({ ...value, revision: value.revision + 1 }));
    }
  }, [homeRequest]);
  useEffect(() => {
    if (!creating && !selectedId && returnTo) {
      window.scrollTo(0, listScroll);
      const target = document.getElementById(`admin-city-${returnTo}`) || addButton.current;
      target?.focus({ preventScroll: true });
      if (target) {
        const rect = target.getBoundingClientRect();
        const header = document.querySelector('.admin-api-app .adm-header');
        const top = header?.getBoundingClientRect().bottom || 0;
        if (rect.top < Math.max(0, top) || rect.bottom > window.innerHeight)
          target.scrollIntoView({ block: 'center' });
      }
    }
  }, [creating, selectedId, returnTo, listScroll]);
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
      <div hidden={creating || selectedId !== null}>
        <div className="adm-page-heading adm-city-heading">
          <div>
            <span className="adm-eyebrow">CITY MANAGEMENT</span>
            <h1>도시 관리</h1>
          </div>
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
        <p className="adm-hint">입력이나 클릭 없이 1시간이 지나면 로그인이 만료돼요.</p>
        <SafetyQueue
          active={!creating && !selectedId}
          api={api}
          onOpen={select}
          onUnauthorized={onUnauthorized}
        />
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
          key={JSON.stringify([query.q, query.visibility])}
          api={api}
          query={query}
          onSelect={select}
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
          onUnauthorized={onUnauthorized}
          adminId={adminId}
          initialMode={initialMode}
          onGuardChange={onGuardChange}
        />
      )}
    </>
  );
}
