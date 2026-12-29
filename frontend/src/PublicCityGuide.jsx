import React, { useEffect, useRef, useState } from 'react';
import Icon from './Icon';
import ExperienceList from './ExperienceList';
import { safeLink } from './publicApi';
import { emptySafetyMessage, guideTabFromHash } from './cityGuide';
import {
  publisherTypes,
  reliabilityStatuses,
  reviewStates,
  safetyLevels,
  sourceChannels,
} from './safetyLabels';
import './public-api.css';

const koreanTime = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul',
  year: 'numeric',
  month: 'short',
  day: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
});
const displayTime = (value) => koreanTime.format(new Date(value));
const noticePeriodLabels = {
  UPCOMING: '적용 예정 정보',
  CURRENT: '현재 적용 기간',
  EXPIRED: '예정 종료 시각 경과',
};

function DisclosureLabel({ children }) {
  return (
    <summary>
      <span>{children}</span>
      <Icon name="down" />
    </summary>
  );
}

function Sources({ items = [], safety = false }) {
  if (!items?.length) return null;
  return (
    <ul className="content-sources">
      {items.map((source) => (
        <li key={source.sourceDocumentId}>
          <a href={safeLink(source.url)} target="_blank" rel="noreferrer">
            {!safety && source.publisher && source.publisher + ' · '}
            {source.title} ↗
          </a>
          {safety && (
            <span className="source-publisher">
              {[
                source.publisher,
                publisherTypes[source.publisherType],
                sourceChannels[source.channel],
              ]
                .filter(Boolean)
                .join(' · ')}
            </span>
          )}
          {safety && source.sourcePublishedAt && (
            <span>
              원문 발표{' '}
              <time dateTime={source.sourcePublishedAt}>
                {displayTime(source.sourcePublishedAt)}
              </time>
            </span>
          )}
          {safety && source.checkedAt && (
            <span>
              마지막 확인 <time dateTime={source.checkedAt}>{displayTime(source.checkedAt)}</time>
            </span>
          )}
          {!safety && source.checkedAt && (
            <span>등록 검토 {new Date(source.checkedAt).toLocaleDateString('ko-KR')}</span>
          )}
        </li>
      ))}
    </ul>
  );
}

function SafetyItems({ title, safety }) {
  return (
    <section className="safety-items">
      <div className="safety-section-heading">
        <h4>{title}</h4>
        <span>{reviewStates[safety?.reviewState || 'UNVERIFIED']}</span>
      </div>
      {!safety?.items.length && <p>{emptySafetyMessage(safety?.reviewState).heading}.</p>}
      {safety?.items.map((item) => (
        <article className="safety-notice" key={item.id}>
          <div className="notice-badges">
            {item.kind === 'OFFICIAL_ADVISORY' && (
              <span className="notice-category">
                {item.assessment === 'NOT_ISSUED'
                  ? '공식 경보 미발령'
                  : ['공식 경보', safetyLevels[item.officialLevel]].filter(Boolean).join(' · ')}
              </span>
            )}
            <span className="notice-state" data-status={item.reliabilityStatus || 'ACTIVE'}>
              {reliabilityStatuses[item.reliabilityStatus || 'ACTIVE']}
            </span>
          </div>
          <h5>{item.title}</h5>
          <p>{item.body}</p>
          {item.conflictSummary && (
            <p className="safety-dispute">
              <strong>출처별 차이</strong> {item.conflictSummary}
            </p>
          )}
          <dl className="notice-scope">
            <dt>적용 지역</dt>
            <dd>
              {[...new Set([item.originalScopeText, item.cityScopeNote].filter(Boolean))].join(
                ' · ',
              )}
            </dd>
            {noticePeriodLabels[item.temporalStatus] && (
              <>
                <dt>적용 시점</dt>
                <dd>{noticePeriodLabels[item.temporalStatus]}</dd>
              </>
            )}
          </dl>
          {item.effectiveFrom && <p>적용 시작 {displayTime(item.effectiveFrom)} (한국시간)</p>}
          {item.effectiveUntil && <p>예정 종료 {displayTime(item.effectiveUntil)} (한국시간)</p>}
          {item.temporalStatus === 'EXPIRED' && (
            <p>예정 종료 시각이 지났습니다. 실제 종료 여부는 다음 확인 때 갱신해요.</p>
          )}
          {item.sources?.some((s) => s.checkedAt) && (
            <p className="notice-last-check">
              마지막 원문 확인 ·{' '}
              {displayTime(
                Math.max(
                  ...item.sources.filter((s) => s.checkedAt).map((s) => Date.parse(s.checkedAt)),
                ),
              )}{' '}
              (한국시간)
            </p>
          )}
          <details className="notice-evidence">
            <DisclosureLabel>원문과 확인 기록 {item.sources?.length || 0}개</DisclosureLabel>
            <small>아래 시각은 한국시간 기준이에요.</small>
            <Sources items={item.sources} safety />
          </details>
        </article>
      ))}
    </section>
  );
}

export function CityHeading({ city, showCountry = true }) {
  const english = city.nameEn && city.nameEn !== city.nameKo;
  return (
    <div className="guide-heading">
      <h2>{city.nameKo}</h2>
      {(showCountry || english) && (
        <span>
          {showCountry && city.country.nameKo}
          {showCountry && english && ' · '}
          {english && <span lang="en">{city.nameEn}</span>}
        </span>
      )}
    </div>
  );
}

function PhotoCredit({ photo }) {
  const source = safeLink(photo.sourceUrl);
  const license = safeLink(photo.licenseUrl);
  const terms = !photo.sourceUrl && !photo.licenseName ? '직접 촬영' : photo.licenseName;
  return (
    <div className="photo-credit-info">
      {photo.workTitle && <strong>{photo.workTitle}</strong>}
      {photo.caption && photo.caption !== photo.workTitle && <p>{photo.caption}</p>}
      <p>
        {photo.creatorName || '저작자 미확인'}
        {source && (
          <>
            {' · '}
            <a href={source} target="_blank" rel="noreferrer">
              사진 원문
            </a>
          </>
        )}
        {license ? (
          <>
            {' · '}
            <a href={license} target="_blank" rel="noreferrer">
              {terms || '이용 조건'}
            </a>
          </>
        ) : terms ? (
          ' · ' + terms
        ) : null}
      </p>
      <p>웹용으로 축소·압축하고 화면 비율에 맞춰 일부를 잘라 표시했어요.</p>
    </div>
  );
}

// 첫 실패 시 동일한 공개 주소로 한 번만 다시 요청함. 서명된 주소도 변경하지 않음.
function PhotoImage({ photo, large = false, thumbnail = false, onOpen }) {
  const [failures, setFailures] = useState(0);
  const failed = failures >= 2;
  const image = !failed && (
    <img
      key={failures}
      src={large ? photo.largeImageUrl || photo.imageUrl : photo.imageUrl}
      alt={photo.altText}
      style={
        large ? undefined : { objectPosition: `${photo.focusX ?? 50}% ${photo.focusY ?? 50}%` }
      }
      onError={() => setFailures(failures + 1)}
    />
  );
  if (failed && !thumbnail) {
    return (
      <p className="photo-error" role="status">
        사진을 불러오지 못했어요.
        <button type="button" onClick={() => setFailures(0)}>
          다시 시도
        </button>
      </p>
    );
  }
  if (large) return image;
  return (
    <button
      type="button"
      className={thumbnail ? 'guide-thumbnail' : 'guide-photo-open'}
      aria-label={failed ? '사진 재시도' : '사진 크게 보기'}
      aria-description={failed ? undefined : photo.altText}
      aria-haspopup={failed ? undefined : 'dialog'}
      onClick={failed ? () => setFailures(0) : onOpen}
    >
      {failed ? '사진 재시도' : image}
    </button>
  );
}

function PhotoViewer({ photo, thumbnail = false }) {
  const dialog = useRef(null);
  const trigger = useRef(null);
  const scrollTop = useRef(0);
  const [open, setOpen] = useState(false);

  function openPhoto(event) {
    trigger.current = event.currentTarget;
    scrollTop.current = trigger.current.closest('.detail').scrollTop;
    setOpen(true);
    dialog.current.showModal();
  }

  function restorePanel() {
    if (!dialog.current || dialog.current.open) return;
    setOpen(false);
    // close 이벤트는 비동기로 도착하므로 이미 다른 탭으로 옮긴 초점은 유지함.
    const button = trigger.current;
    if (!button.isConnected || ![button, document.body].includes(document.activeElement)) return;
    button.focus({ preventScroll: true });
    button.closest('.detail').scrollTop = scrollTop.current;
  }

  return (
    <>
      <PhotoImage photo={photo} thumbnail={thumbnail} onOpen={openPhoto} />
      <dialog
        ref={dialog}
        className="guide-photo-dialog"
        aria-label="사진 크게 보기"
        onKeyDown={(event) => {
          // 기본 Esc 닫기는 유지하고 지도의 상세 닫기까지 전파되지 않게 함.
          if (event.key === 'Escape') event.stopPropagation();
        }}
        onClick={(event) => {
          if (event.target === event.currentTarget) event.currentTarget.close();
        }}
        onClose={restorePanel}
      >
        {open && <PhotoImage photo={photo} large />}
        <div className="photo-dialog-footer">
          {open && <PhotoCredit photo={photo} />}
          <button type="button" aria-label="사진 닫기" onClick={() => dialog.current.close()}>
            <Icon name="close" />
          </button>
        </div>
      </dialog>
    </>
  );
}

function PhotoGallery({ photos, current, onSelect }) {
  const [showCredit, setShowCredit] = useState(false);
  const touch = useRef(null);
  const photo = photos[current];
  function move(direction) {
    onSelect(photos[(current + direction + photos.length) % photos.length].assetId);
    setShowCredit(false);
  }
  return (
    <figure className="city-photo">
      <div
        className="city-photo-frame"
        onTouchStart={(event) => {
          if (event.target.closest('dialog') || event.touches.length !== 1) {
            touch.current = null;
            return;
          }
          const finger = event.touches[0];
          touch.current = [finger.clientX, finger.clientY];
        }}
        onTouchCancel={() => {
          touch.current = null;
        }}
        onTouchEnd={(event) => {
          if (!touch.current) return;
          const finger = event.changedTouches[0];
          const dx = finger.clientX - touch.current[0];
          const dy = finger.clientY - touch.current[1];
          if (photos.length > 1 && Math.abs(dx) > 45 && Math.abs(dx) > Math.abs(dy)) {
            move(dx < 0 ? 1 : -1);
          }
          touch.current = null;
        }}
      >
        <PhotoViewer key={photo.imageUrl} photo={photo} />
        {photos.length > 1 && (
          <div className="photo-controls">
            <button type="button" aria-label="이전 사진" onClick={() => move(-1)}>
              <Icon name="left" />
            </button>
            <span aria-live="polite">
              {current + 1} / {photos.length}
            </span>
            <button type="button" aria-label="다음 사진" onClick={() => move(1)}>
              <Icon name="right" />
            </button>
          </div>
        )}
        <button
          className="guide-photo-credit"
          type="button"
          aria-label="사진 출처와 이용 조건 보기"
          title="사진 출처와 이용 조건 보기"
          aria-controls="guide-photo-terms"
          aria-expanded={showCredit}
          onClick={() => setShowCredit(!showCredit)}
        >
          사진 출처
        </button>
      </div>
      <figcaption id="guide-photo-terms" hidden={!showCredit}>
        <PhotoCredit photo={photo} />
      </figcaption>
    </figure>
  );
}

const travelGroups = [
  ['visitPeriods', '방문 시기'],
  ['arrival', '가는 방법'],
  ['localTransport', '현지 이동'],
  ['considerations', '알아둘 점'],
];

function GuideSources({ city }) {
  const citedItems = [
    ...city.experiences,
    ...travelGroups.flatMap(([field]) => city[field]),
  ].filter((item) => item.sources?.length);
  if (!city.photos.length && !citedItems.length) return null;
  return (
    <details className="guide-references">
      <DisclosureLabel>자료와 출처</DisclosureLabel>
      {city.photos.length > 0 && (
        <details id="guide-photo-record">
          <DisclosureLabel>사진과 이용 조건</DisclosureLabel>
          {city.photos.map((photo, index) => (
            <article
              key={photo.assetId}
              data-photo-credit
              tabIndex={-1}
              aria-label={`사진 ${index + 1} 출처와 이용 조건`}
            >
              {city.photos.length > 1 && (
                <h4>
                  사진 {index + 1} · {photo.altText}
                </h4>
              )}
              <PhotoCredit photo={photo} />
            </article>
          ))}
        </details>
      )}
      {citedItems.length > 0 && (
        <details>
          <DisclosureLabel>일반 여행 정보의 출처</DisclosureLabel>
          {citedItems.map((item) => (
            <article key={item.id}>
              <h4>{item.title}</h4>
              <Sources items={item.sources} />
            </article>
          ))}
        </details>
      )}
    </details>
  );
}

const sections = [
  ['experiences', '둘러보기'],
  ['travel', '여행 준비'],
  ['safety', '안전정보'],
];

export default function PublicCityGuide({ city, preview }) {
  const [active, setActive] = useState(() => guideTabFromHash(window.location.hash));
  const [photoId, setPhotoId] = useState(null);
  const photoIndex = Math.max(
    0,
    city.photos.findIndex((photo) => photo.assetId === photoId),
  );
  const photo = city.photos[photoIndex];
  const guide = useRef(null);
  const tabs = useRef({});
  useEffect(() => {
    const sync = () => setActive(guideTabFromHash(window.location.hash));
    window.addEventListener('hashchange', sync);
    return () => window.removeEventListener('hashchange', sync);
  }, []);
  function choose(key, focus = false) {
    if (key === active) return;
    const url = new URL(window.location.href);
    if (key === 'safety') {
      url.searchParams.set('city', city.id);
      url.searchParams.delete('cityName');
      url.hash = 'safety';
    } else if (url.hash === '#safety') url.hash = '';
    if (url.href !== location.href) window.history.replaceState(window.history.state, '', url);
    setActive(key);
    if (focus) tabs.current[key]?.focus({ preventScroll: true });
    guide.current?.closest('.detail')?.scrollTo({ top: 0, behavior: 'instant' });
  }
  function onTabKey(event, index) {
    const keys = {
      ArrowRight: (index + 1) % sections.length,
      ArrowLeft: (index + sections.length - 1) % sections.length,
      Home: 0,
      End: sections.length - 1,
    };
    if (!(event.key in keys)) return;
    event.preventDefault();
    choose(sections[keys[event.key]][0], true);
  }
  const countryItems = city.countrySafety?.items || [];
  const cityItems = city.safety?.items || [];
  const count = countryItems.length + cityItems.length;
  const empty = emptySafetyMessage(city.safety?.reviewState);
  const cityScope = { title: city.nameKo + ' 도시 안내', data: city.safety };
  const countryScope = { title: city.country.nameKo + ' 전국 공지', data: city.countrySafety };
  const scopes = cityItems.length
    ? [cityScope, ...(countryItems.length ? [countryScope] : [])]
    : [countryScope, cityScope];

  const exampleLink = preview.exampleUrl && (
    <a className="guide-example-link" href={preview.exampleUrl}>
      가상 공지 예시 보기 <span aria-hidden="true">↗</span>
    </a>
  );
  return (
    <div ref={guide} className="city-guide" data-section={active}>
      <div className="guide-title" data-has-photo={Boolean(photo)}>
        <CityHeading city={city} />
        {photo && active !== 'experiences' && (
          <PhotoViewer key={photo.imageUrl} photo={photo} thumbnail />
        )}
      </div>
      <div className="guide-tabs" role="tablist" aria-label="도시 상세 항목">
        {sections.map(([key, text], index) => (
          <button
            key={key}
            role="tab"
            type="button"
            id={'guide-tab-' + key}
            aria-label={key === 'safety' ? text : undefined}
            aria-describedby={key === 'safety' ? 'guide-safety-status' : undefined}
            aria-selected={active === key}
            aria-controls={'guide-section-' + key}
            tabIndex={active === key ? 0 : -1}
            ref={(node) => {
              tabs.current[key] = node;
            }}
            onClick={() => choose(key)}
            onKeyDown={(e) => onTabKey(e, index)}
          >
            {text}
            {key === 'safety' && (
              <span className="guide-notice-count" id="guide-safety-status" data-notice={count > 0}>
                {count ? count + '건' : reviewStates[city.safety?.reviewState || 'UNVERIFIED']}
              </span>
            )}
          </button>
        ))}
      </div>
      {sections.map(([key]) => (
        <section
          role="tabpanel"
          id={'guide-section-' + key}
          aria-labelledby={'guide-tab-' + key}
          key={key}
          tabIndex={0}
          hidden={active !== key}
          className="guide-content"
        >
          {active === key && key === 'experiences' && (
            <>
              {photo && (
                <PhotoGallery photos={city.photos} current={photoIndex} onSelect={setPhotoId} />
              )}
              {city.tagline?.trim() && <p className="guide-tagline">{city.tagline}</p>}
              <ExperienceList items={city.experiences.slice(0, 3)} />
              {city.tags.length > 0 && (
                <ul className="guide-tags" aria-label="도시 특징">
                  {city.tags.map((tag) => (
                    <li key={tag.id} title={tag.labelEn}>
                      {tag.labelKo}
                    </li>
                  ))}
                </ul>
              )}
            </>
          )}
          {active === key && key === 'travel' && (
            <div className="guide-travel">
              {travelGroups.map(([field, title], index) => (
                <details key={field} open={index === 0}>
                  <DisclosureLabel>{title}</DisclosureLabel>
                  {city[field].length ? (
                    city[field].map((item) => (
                      <article key={item.id}>
                        <h4>{item.title}</h4>
                        <p>{item.body}</p>
                      </article>
                    ))
                  ) : (
                    <p className="guide-muted">아직 확인한 정보가 없어요.</p>
                  )}
                </details>
              ))}
            </div>
          )}
          {active === key && key === 'safety' && (
            <section className="guide-safety safety-detail">
              {preview.simulation && (
                <div className="guide-simulation-note">
                  <strong>가상 공지 예시</strong>
                  <p>검수용 시연 자료입니다. 실제 여행 경보는 아래 공식 안내에서 확인해주세요.</p>
                </div>
              )}
              <h3>{count ? '여행 전 확인할 안전 공지' : empty.heading}</h3>
              {count ? (
                scopes.map((scope) => (
                  <SafetyItems key={scope.title} title={scope.title} safety={scope.data} />
                ))
              ) : (
                <p className="guide-safety-empty">
                  출발 전 외교부와 현지 당국의 최신 안내를 확인해주세요.
                </p>
              )}
              <div className="guide-safety-links">
                <a href="https://www.0404.go.kr/" target="_blank" rel="noreferrer">
                  외교부 해외안전여행 <span aria-hidden="true">↗</span>
                </a>
                {exampleLink}
              </div>
            </section>
          )}
        </section>
      ))}
      <GuideSources city={city} />
    </div>
  );
}
