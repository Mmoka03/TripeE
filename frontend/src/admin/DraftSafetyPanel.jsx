import React, { useEffect, useState } from 'react';
import AdminSafetyFields from './AdminSafetyFields';
import { SafetySnapshot } from './AdminSafetyEditor';

export default function DraftSafetyPanel({ api, cityId, editor, form, blocked }) {
  const [latest, setLatest] = useState(null);
  const [attempt, setAttempt] = useState(0);
  const [error, setError] = useState('');
  useEffect(() => {
    const ctrl = new AbortController();
    setError('');
    setLatest(null);
    api
      .safety(cityId, ctrl.signal)
      .then((result) => {
        if (!ctrl.signal.aborted) setLatest(result.data);
      })
      .catch((failure) => {
        if (!ctrl.signal.aborted) setError(failure.message);
      });
    return () => ctrl.abort();
  }, [api, cityId, attempt]);
  const edit = (safetyDraft) => editor.change((value) => ({ ...value, safetyDraft }));
  const changed = latest && latest.revisionId !== form.baseSafetyRevisionId;
  return (
    <section className="adm-card">
      <h3>도시 초안의 안전정보</h3>
      {error && <p role="alert">{error}</p>}
      {latest ? (
        <details open={changed || undefined}>
          <summary>현재 공개된 도시 안전정보</summary>
          <SafetySnapshot data={latest} />
        </details>
      ) : (
        !error && <p role="status">공개 버전을 확인하고 있어요.</p>
      )}
      <button type="button" onClick={() => setAttempt((v) => v + 1)}>
        최신 공개본 확인
      </button>
      {changed && (
        <p className="adm-notice">
          초안 작성 후 안전정보가 별도로 게시됐어요. 두 문안과 출처를 대조한 뒤 초안에 반영해주세요.
        </p>
      )}
      {form.safetyDraft ? (
        <>
          <AdminSafetyFields api={api} form={form.safetyDraft} onChange={edit} />
          {changed && (
            <button
              type="button"
              disabled={blocked}
              onClick={() => {
                if (
                  window.confirm('최신 공개본과 비교한 현재 입력을 안전정보 초안으로 저장할까요?')
                )
                  editor.reviewSafety(latest.revisionId, form.safetyDraft);
              }}
            >
              대조한 내 문안을 초안에 반영
            </button>
          )}
        </>
      ) : (
        <p>안전정보를 수정하지 않으면 도시 게시 시점의 최신 안전정보를 사용해요.</p>
      )}
      {latest && (
        <button
          type="button"
          disabled={blocked}
          onClick={() => {
            if (
              form.safetyDraft &&
              !window.confirm('입력한 안전정보를 최신 공개본으로 교체할까요?')
            )
              return;
            if (changed) {
              if (window.confirm('검토한 최신 안전정보를 도시 초안에 저장할까요?'))
                editor.reviewSafety(latest.revisionId, latest);
            } else edit(structuredClone(latest));
          }}
        >
          {form.safetyDraft ? '최신 공개본으로 초안 교체' : '공개본을 기준으로 안전정보 편집'}
        </button>
      )}
    </section>
  );
}
