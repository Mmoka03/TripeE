import React, { useState } from 'react';
import { safeLink } from '../publicApi';
import { publisherTypes, sourceChannels } from '../safetyLabels';
import { Field } from './AdminFields';

export function Choice({ label, value, options, onChange, disabled }) {
  return (
    <Field label={label}>
      <select value={value} disabled={disabled} onChange={(event) => onChange(event.target.value)}>
        {Object.entries(options).map(([key, name]) => (
          <option key={key} value={key}>
            {name}
          </option>
        ))}
      </select>
    </Field>
  );
}

export function InstantField({ label, value, onChange }) {
  const time = value ? new Date(value).toISOString().slice(0, 19) : '';
  return (
    <Field label={label + ' (UTC)'}>
      <input
        type="datetime-local"
        step="1"
        value={time}
        onChange={(event) =>
          onChange(event.target.value ? new Date(event.target.value + 'Z').toISOString() : null)
        }
      />
    </Field>
  );
}

export function SourcePicker({ api, onSelect, linked, onEntryEnd }) {
  const [query, setQuery] = useState('');
  const [results, setResults] = useState(null);
  const [source, setSource] = useState(null);
  const [savedId, setSavedId] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const update = (key, value) => setSource((previous) => ({ ...previous, [key]: value }));
  async function load(create) {
    setBusy(true);
    setError('');
    try {
      if (create) {
        if (!source.url.trim() || !source.title.trim())
          throw new Error('원문 링크와 제목을 입력해주세요.');
        if (
          ['GOVERNMENT', 'TOURISM', 'OPERATOR'].includes(source.publisherType) &&
          !source.publisher.trim()
        ) {
          throw new Error('원문을 발행한 기관이나 운영 주체의 이름을 입력해주세요.');
        }
        const saved = await api.createSource({
          ...source,
          title: source.title.trim(),
          url: source.url.trim(),
          publisher: source.publisher.trim() || null,
        });
        setResults([saved]);
        setSavedId(saved.id);
        setSource(null);
        onEntryEnd?.();
      } else {
        setResults((await api.sources(query.trim())).items);
        setSavedId(null);
      }
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <details className="adm-source-picker">
      <summary>출처 검색·등록</summary>
      <Field label="제목·발행처·URL 검색">
        <input
          maxLength={100}
          value={query}
          onChange={(event) => setQuery(event.target.value)}
          onKeyDown={(event) => {
            if (event.key !== 'Enter' || event.nativeEvent.isComposing) return;
            event.preventDefault();
            if (!busy) load(false);
          }}
        />
      </Field>
      <div className="adm-actions">
        <button type="button" disabled={busy} onClick={() => load(false)}>
          출처 검색
        </button>
        <button
          type="button"
          disabled={busy || !!source}
          onClick={() =>
            setSource({
              url: '',
              title: '',
              publisher: '',
              publisherType: 'UNKNOWN',
              channel: 'WEBSITE',
              sourcePublishedAt: null,
            })
          }
        >
          새 출처 등록
        </button>
      </div>
      {source && (
        <fieldset disabled={busy} data-source-entry="">
          {onEntryEnd && (
            <p className="adm-hint">
              출처를 먼저 저장한 뒤 ‘이 항목에 연결’을 눌러 주세요. 연결한 내용은 초안 저장 시
              반영돼요.
            </p>
          )}
          <Field label="원문 링크">
            <input
              data-draft-field={onEntryEnd ? 'content.pending' : undefined}
              type="url"
              maxLength={4096}
              value={source.url}
              onChange={(e) => update('url', e.target.value)}
            />
          </Field>
          <Field label="원문 제목">
            <input
              maxLength={500}
              value={source.title}
              onChange={(e) => update('title', e.target.value)}
            />
          </Field>
          <Field label="발행처 이름">
            <input
              maxLength={200}
              value={source.publisher}
              onChange={(e) => update('publisher', e.target.value)}
            />
          </Field>
          <div className="adm-grid two">
            <Choice
              label="발행 주체"
              options={publisherTypes}
              value={source.publisherType}
              onChange={(v) => update('publisherType', v)}
            />
            <Choice
              label="게시 경로"
              options={sourceChannels}
              value={source.channel}
              onChange={(v) => update('channel', v)}
            />
            {source.channel === 'SNS' && (
              <p className="adm-hint">
                발행 기관 공식 사이트에서 이 계정으로 연결되는지 확인하고, 항목에 연결한 뒤 근거
                메모에 해당 주소를 남겨주세요.
              </p>
            )}
            <InstantField
              label="원문 발표 시각"
              value={source.sourcePublishedAt}
              onChange={(v) => update('sourcePublishedAt', v)}
            />
          </div>
          <div className="adm-actions">
            <button type="button" onClick={() => load(true)}>
              출처 저장
            </button>
            <button
              type="button"
              onClick={() => {
                setSource(null);
                setError('');
                onEntryEnd?.();
              }}
            >
              등록 취소
            </button>
          </div>
        </fieldset>
      )}
      {error && (
        <p className="adm-message error" role="alert">
          {error}
        </p>
      )}
      {busy && <p role="status">출처를 확인하고 있어요.</p>}
      {savedId && onEntryEnd && !linked.some((entry) => entry.sourceDocument.id === savedId) && (
        <p role="status">출처를 저장했어요. 이 항목에는 아직 연결되지 않았어요.</p>
      )}
      {results && !results.length && <p role="status">검색한 출처가 없어요.</p>}
      {results?.map((doc) => {
        const exists = linked.some((entry) => entry.sourceDocument.id === doc.id);
        return (
          <div className="adm-source-result" key={doc.id}>
            <a target="_blank" rel="noreferrer" href={safeLink(doc.url)}>
              {doc.publisher || doc.title} · {doc.title}
            </a>
            <button type="button" disabled={exists || busy} onClick={() => onSelect(doc)}>
              {exists ? '연결됨' : '이 항목에 연결'}
            </button>
          </div>
        );
      })}
    </details>
  );
}

export default function SafetySourceEditor({ api, sources, onChange, rechecking }) {
  function edit(index, patch) {
    onChange(
      sources.map((source, position) =>
        position === index ? { ...source, reviewAction: 'KEEP', ...patch } : source,
      ),
    );
  }
  return (
    <section aria-label="항목 근거">
      <h4>원문 대조</h4>
      {sources.map((source, index) => {
        const doc = source.sourceDocument;
        return (
          <div className="adm-draft-source" key={doc.id}>
            <a href={safeLink(doc.url)} target="_blank" rel="noreferrer">
              {doc.title} ↗
            </a>
            <p>
              {[doc.publisher, publisherTypes[doc.publisherType], sourceChannels[doc.channel]]
                .filter(Boolean)
                .join(' · ')}
            </p>
            {doc.sourcePublishedAt && (
              <p>원문 발표 {new Date(doc.sourcePublishedAt).toLocaleString('ko-KR')}</p>
            )}
            <Field label="대조한 원문 구절 (관리자용)">
              <textarea
                maxLength={4000}
                value={source.evidenceExcerpt || ''}
                onChange={(e) => edit(index, { evidenceExcerpt: e.target.value })}
              />
            </Field>
            <Field
              label="검토 근거 메모 (관리자용)"
              hint={
                doc.channel === 'SNS'
                  ? '기관 계정이라면 공식 사이트에서 이 계정으로 연결되는 주소도 남겨주세요.'
                  : undefined
              }
            >
              <textarea
                maxLength={4000}
                value={source.evidenceNote || ''}
                onChange={(e) => edit(index, { evidenceNote: e.target.value })}
              />
            </Field>
            <label className="adm-check">
              <input
                type="checkbox"
                disabled={rechecking}
                checked={source.reviewAction === 'CONFIRM'}
                onChange={(e) =>
                  edit(index, { reviewAction: e.target.checked ? 'CONFIRM' : 'KEEP' })
                }
              />
              이 문안의 장소·시각·내용을 원문과 대조했음
            </label>
            {rechecking && <small>재확인 중에는 이전 확인일을 유지해요.</small>}
            {source.checkedAt && (
              <small>
                이전 확인 {new Date(source.checkedAt).toLocaleString('ko-KR')} ·{' '}
                {source.checkedBy?.displayName}
              </small>
            )}
            <button
              type="button"
              onClick={() => onChange(sources.filter((_, position) => position !== index))}
            >
              출처 연결 해제
            </button>
          </div>
        );
      })}
      <SourcePicker
        api={api}
        linked={sources}
        onSelect={(doc) =>
          onChange([
            ...sources,
            { sourceDocument: doc, evidenceNote: '', evidenceExcerpt: '', reviewAction: 'KEEP' },
          ])
        }
      />
    </section>
  );
}
