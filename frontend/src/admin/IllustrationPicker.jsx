import React, { useEffect, useRef, useState } from 'react';
import { artworkUrl, experienceArt, searchArt } from '../experienceArt';
import { contentItemKey, publicPreviewItems } from './draftModel';
import './illustrations.css';

function Thumbnail({ code }) {
  const [failure, setFailure] = useState(0);
  const url = artworkUrl(code, failure === 1);
  if (!url || failure > 1)
    return (
      <span className="art-empty" aria-hidden="true">
        {code ? '!' : '+'}
      </span>
    );
  return <img width="44" height="44" alt="" src={url} onError={() => setFailure(failure + 1)} />;
}

function Picker({ entries, item, others, onChange, onClose }) {
  const dialog = useRef(null);
  const [query, setQuery] = useState('');
  const [group, setGroup] = useState('');
  const [choice, setChoice] = useState(item.illustrationCode || null);
  const current = entries.find((entry) => entry.code === choice);
  const matches = searchArt(entries, query, group);
  const groups = [...new Set(entries.map((entry) => entry.group))];
  const duplicate = choice && others.some((other) => other.illustrationCode === choice);
  useEffect(() => {
    const node = dialog.current;
    node.showModal();
    return () => node.close();
  }, []);
  useEffect(() => {
    dialog.current.querySelector('.art-grid').scrollTop = 0;
  }, [query, group]);
  function closePicker() {
    dialog.current.close();
    onClose();
  }
  return (
    <dialog
      className="art-dialog"
      aria-labelledby="art-title"
      ref={dialog}
      onCancel={(e) => {
        e.preventDefault();
        closePicker();
      }}
      onKeyDown={(e) => {
        if (e.key === 'Enter' && e.target.type === 'search') e.preventDefault();
      }}
    >
      <div className="art-head">
        <div>
          <h3 id="art-title">삽화 선택</h3>
          <p>{item.title || '제목 없는 대표 경험'}</p>
        </div>
        <button type="button" aria-label="선택 취소" onClick={closePicker}>
          ×
        </button>
      </div>
      <div className="art-filters">
        <label>
          <svg
            aria-hidden="true"
            viewBox="0 0 24 24"
            width="19"
            height="19"
            stroke="currentColor"
            fill="none"
            strokeWidth="1.8"
          >
            <circle cx="10" cy="10" r="7" />
            <path d="M15 15l6 6" />
          </svg>
          <input
            type="search"
            aria-label="삽화 검색"
            placeholder="도시, 명소, 경험 검색"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />
        </label>
        <select value={group} aria-label="삽화 분류" onChange={(e) => setGroup(e.target.value)}>
          <option value="">전체 분류</option>
          {groups.map((name) => (
            <option key={name}>{name}</option>
          ))}
        </select>
      </div>
      <div className="art-results">
        <span role="status">삽화 {matches.length}개</span>
        {(query || group) && (
          <button
            type="button"
            onClick={() => {
              setQuery('');
              setGroup('');
            }}
          >
            검색 초기화
          </button>
        )}
      </div>
      <div className="art-grid">
        {matches.map((entry) => (
          <button
            key={entry.code}
            type="button"
            aria-pressed={choice === entry.code}
            onClick={() => setChoice(entry.code)}
          >
            <Thumbnail code={entry.code} />
            <span>{entry.label}</span>
          </button>
        ))}
        {!matches.length && <p>일치하는 삽화가 없어요. 분류나 검색어를 바꿔 보세요.</p>}
      </div>
      <div className="art-selection">
        <div aria-live="polite">
          <strong>{current?.label || (choice ? '목록에 없는 삽화' : '미지정')}</strong>
          {duplicate && (
            <span className="art-warning">
              다른 공개 항목에도 쓰인 삽화예요. 그대로 적용할 수 있어요.
            </span>
          )}
        </div>
        <div>
          {choice && (
            <button type="button" onClick={() => setChoice(null)}>
              선택 해제
            </button>
          )}
          <button
            type="button"
            className="adm-primary"
            disabled={choice === (item.illustrationCode || null)}
            onClick={() => {
              onChange(choice);
              closePicker();
            }}
          >
            {choice || !item.illustrationCode ? '적용' : '해제 적용'}
          </button>
        </div>
      </div>
    </dialog>
  );
}

export function IllustrationSummary({ items, onChange, disabled }) {
  const [editing, setEditing] = useState(null);
  const [catalog, setCatalog] = useState(null);
  const [attempt, setAttempt] = useState(0);
  const shown = publicPreviewItems(items).filter((item) => item.kind === 'EXPERIENCE');
  const { count, complete, duplicates } = experienceArt(shown);
  const chosen = shown.find((item) => contentItemKey(item) === editing);
  useEffect(() => {
    const request = new AbortController();
    fetch('/illustrations/catalog.json', { signal: request.signal })
      .then((res) => (res.ok ? res.json() : null))
      .then((rows) => {
        if (!request.signal.aborted) setCatalog(Array.isArray(rows) ? rows : []);
      })
      .catch(() => {
        if (!request.signal.aborted) setCatalog([]);
      });
    return () => request.abort();
  }, [attempt]);
  useEffect(() => {
    if (disabled) setEditing(null);
  }, [disabled]);
  if (!shown.length)
    return <p className="adm-notice">대표 경험을 선정하면 이곳에서 삽화를 지정할 수 있어요.</p>;
  return (
    <section className="adm-card adm-art" aria-label="공개 대상 삽화">
      <div className="art-heading">
        <h3>
          대표 경험 삽화{' '}
          <span>
            {count} / {shown.length}
          </span>
        </h3>
        <span>{complete ? '삽화와 함께 표시' : '글만 표시'}</span>
      </div>
      <p role="status">
        {complete
          ? '공개 순서대로 모든 항목에 삽화가 표시돼요.'
          : count
            ? '모든 항목에 삽화를 지정해야 그림이 보여요. 지금 게시하면 글만 표시돼요.'
            : '삽화는 선택 사항이에요. 모두 지정하면 공개 화면에 그림이 함께 표시돼요.'}
      </p>
      <div className="art-slots">
        {shown.map((item, i) => {
          const code = item.illustrationCode;
          const entry = catalog?.find((e) => e.code === code);
          const title = item.title || '제목 없는 대표 경험';
          return (
            <button
              type="button"
              key={contentItemKey(item)}
              data-empty={!code}
              disabled={disabled || !catalog?.length}
              onClick={() => setEditing(contentItemKey(item))}
              aria-label={title + ' 삽화 ' + (code ? '변경' : '선택')}
            >
              <Thumbnail key={code} code={code} />
              <span>
                <strong>
                  {i + 1}. {title}
                </strong>
                <small>{code ? entry?.label || code : '삽화 선택'}</small>
              </span>
              <svg
                width="16"
                height="16"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                strokeWidth="2"
                aria-hidden="true"
              >
                <path d="m9 5 7 7-7 7" />
              </svg>
            </button>
          );
        })}
      </div>
      {catalog?.length === 0 && (
        <p role="alert">
          삽화 목록을 불러오지 못했어요.{' '}
          <button
            type="button"
            onClick={() => {
              setCatalog(null);
              setAttempt((a) => a + 1);
            }}
          >
            다시 시도
          </button>
        </p>
      )}
      {duplicates.size > 0 && (
        <p className="art-warning" role="status">
          중복 삽화 ·{' '}
          {Array.from(
            duplicates,
            (code) => catalog?.find((e) => e.code === code)?.label || code,
          ).join(', ')}
          . 같은 그림을 사용해도 저장하고 게시할 수 있어요.
        </p>
      )}
      {chosen && catalog?.length > 0 && !disabled && (
        <Picker
          entries={catalog}
          item={chosen}
          others={shown.filter((item) => item !== chosen)}
          onChange={(code) => onChange(items.indexOf(chosen), 'illustrationCode', code)}
          onClose={() => setEditing(null)}
        />
      )}
    </section>
  );
}
