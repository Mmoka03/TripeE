import React, { useEffect, useState } from 'react';
import { Field } from './AdminFields';
import { safeLink } from '../publicApi';
import { licenses, photoMetadata, rightsIssue } from './photoPolicy';
import './draft-photos.css';

export function RightsFields({ asset = {} }) {
  const [selected, setSelected] = useState(
    asset.sourceKind === 'SELF'
      ? '직접 촬영'
      : licenses.find((l) => l.name === asset.licenseName)?.name || '',
  );
  const terms = licenses.find((l) => l.name === selected);
  return (
    <div>
      <Field label="이용 조건 (필수)">
        <select
          name="licenseName"
          required
          value={selected}
          onChange={(e) => setSelected(e.target.value)}
        >
          <option value="">선택해 주세요</option>
          {licenses.map((l) => (
            <option key={l.name}>{l.name}</option>
          ))}
        </select>
      </Field>
      {terms?.url && (
        <a className="photo-license" href={terms.url} target="_blank" rel="noreferrer">
          {terms.name} 이용 조건 확인 ↗
        </a>
      )}
      {terms?.kind !== 'SELF' && (
        <Field label="사진 원문 주소 (필수)">
          <input
            type="url"
            name="sourceUrl"
            defaultValue={asset.sourceUrl || ''}
            required
            maxLength={4096}
            placeholder="https://"
          />
        </Field>
      )}
      <Field label="작품명">
        <input name="workTitle" defaultValue={asset.workTitle || ''} maxLength={500} />
      </Field>
      <Field label={terms?.kind === 'CC0' ? '저작자' : '저작자 (필수)'}>
        <input name="creatorName" defaultValue={asset.creatorName || ''} maxLength={200} />
      </Field>
      <Field label={terms?.kind === 'SELF' ? '촬영 근거 (필수)' : '이용 근거'}>
        <textarea name="usageNote" rows={2} maxLength={2000} defaultValue={asset.usageNote || ''} />
      </Field>
      <Field label="비공개 증빙 첨부" hint="JPG·PNG 10 MiB 이하. 불필요한 개인정보는 가려 주세요.">
        <input name="evidence" type="file" accept="image/jpeg,image/png" />
      </Field>
    </div>
  );
}

export function resetCheck(event) {
  const { name, form } = event.target;
  if (!['rightsConfirmed', 'altText', 'caption'].includes(name) && form?.elements.rightsConfirmed)
    form.elements.rightsConfirmed.checked = false;
}

function Evidence({ asset, api, onError }) {
  const [rows, setRows] = useState(null);
  const [pending, setPending] = useState(false);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    const abort = new AbortController();
    api
      .photoEvidence(asset.cityId, asset.id, abort.signal)
      .then((r) => {
        if (!abort.signal.aborted) setRows(r.items);
      })
      .catch((e) => {
        if (!abort.signal.aborted) onError(e);
      });
    return () => abort.abort();
  }, [asset.id, asset.cityId, asset.rightsVersion, attempt]);
  const hold = rows?.some((r) => r.retentionHold);
  async function toggle() {
    if (
      pending ||
      !window.confirm(
        hold
          ? '분쟁이 종료됐나요? 보류 해제 후에는 만료된 증빙이 폐기될 수 있어요.'
          : '이 사진의 증빙 폐기를 보류할까요?',
      )
    )
      return;
    setPending(true);
    try {
      setRows((await api.holdEvidence(asset.cityId, asset.id, !hold)).items);
    } catch (e) {
      onError(e);
    } finally {
      setPending(false);
    }
  }
  if (rows === null)
    return (
      <button type="button" onClick={() => setAttempt((x) => x + 1)}>
        증빙 다시 조회
      </button>
    );
  if (!rows.length) return <p>저장된 검수 기록이 없어요.</p>;
  return (
    <div className="photo-records">
      <button type="button" disabled={pending} onClick={toggle}>
        {hold ? '폐기 보류 해제' : '분쟁으로 폐기 보류'}
      </button>
      {rows.map((row) => (
        <div key={row.id}>
          <strong>
            {new Date(row.checkedAt).toLocaleString('ko-KR')} · 관리자 {row.checkedBy}
          </strong>
          <p>
            {[
              row.rightsSnapshot.workTitle,
              row.rightsSnapshot.creatorName,
              row.rightsSnapshot.licenseName,
              row.rightsSnapshot.usageNote,
            ]
              .filter(Boolean)
              .join(' · ')}
          </p>
          {safeLink(row.rightsSnapshot.sourceUrl) && (
            <a target="_blank" rel="noreferrer" href={safeLink(row.rightsSnapshot.sourceUrl)}>
              검수 원문 ↗
            </a>
          )}
          {row.hasFile && (
            <a
              href={
                '/api/v1/admin/cities/' +
                asset.cityId +
                '/photo-assets/' +
                asset.id +
                '/evidence/' +
                row.id +
                '/file'
              }
              download
            >
              증빙 다운로드
            </a>
          )}
        </div>
      ))}
    </div>
  );
}

function RightsCard({ asset, api, onUpdated, onError }) {
  const [mode, setMode] = useState('');
  const [issue, setIssue] = useState('');
  const [busy, setBusy] = useState(false);
  const [records, setRecords] = useState(false);
  const blocked = Boolean(asset.blockedAt);
  const checked = Boolean(asset.rightsCheckedAt);
  const changeMode = (next) => {
    setIssue('');
    setMode(mode === next ? '' : next);
  };
  async function change(action, values) {
    if (busy) return;
    if (
      action === 'block' &&
      !window.confirm(
        '공개 화면과 사진 주소에서 즉시 차단할까요? 다시 공개하려면 재검수가 필요해요.',
      )
    )
      return;
    if (
      action === 'release' &&
      !window.confirm('차단을 해제할까요? 현재 공개본에 포함된 사진만 다시 표시됩니다.')
    )
      return;
    setBusy(true);
    setIssue('');
    try {
      const next = await api.updateRights(asset.cityId, asset, action, values);
      setMode('');
      onUpdated(next);
    } catch (e) {
      if (e.status === 401) onError(e);
      setIssue(
        e.status === 412 ? '다른 관리자가 정보를 변경했어요. 목록을 새로고침해 주세요.' : e.message,
      );
    } finally {
      setBusy(false);
    }
  }
  function save(e) {
    e.preventDefault();
    const data = new FormData(e.currentTarget);
    if (mode === 'correct') return change(mode, { creatorName: data.get('creatorName').trim() });
    const info = photoMetadata(data);
    const error = rightsIssue(info);
    if (error) return setIssue(error);
    if (!blocked && asset.licenseName !== info.licenseName && asset.rightsCheckedAt)
      return setIssue('라이선스를 바꾸려면 먼저 긴급 비공개를 눌러 주세요.');
    change('review', info);
  }
  return (
    <article className="adm-card photo-right">
      <div className="photo-right-main">
        <img loading="lazy" src={asset.imageUrl} alt={asset.workTitle || '관리자 확인용 사진'} />
        <div>
          <h3>{asset.workTitle || '사진 ' + asset.id}</h3>
          <strong className={blocked ? 'photo-stop' : ''}>
            {blocked
              ? checked
                ? '차단 중 · 재공개 가능'
                : '차단 중 · 재검수 필요'
              : !checked
                ? '검수 필요'
                : asset.publiclyVisible
                  ? '공개 중'
                  : '공개본 미포함'}
          </strong>
          <p>
            {[
              asset.creatorName,
              asset.licenseName || (asset.sourceKind === 'SELF' ? '직접 촬영' : ''),
            ]
              .filter(Boolean)
              .join(' · ')}
          </p>
          <div className="photo-credits">
            {safeLink(asset.sourceUrl) && (
              <a href={safeLink(asset.sourceUrl)} target="_blank" rel="noreferrer">
                원문 ↗
              </a>
            )}
            {asset.hasOriginal && (
              <a
                download
                href={
                  '/api/v1/admin/cities/' + asset.cityId + '/photo-assets/' + asset.id + '/original'
                }
              >
                비공개 원본 다운로드
              </a>
            )}
            <button type="button" onClick={() => setRecords(!records)} aria-expanded={records}>
              검수 기록
            </button>
          </div>
        </div>
      </div>
      <div className="photo-actions">
        {(!blocked || checked) && (
          <button
            className="photo-stop"
            type="button"
            disabled={busy}
            onClick={() => change('block')}
          >
            {blocked ? '재검수 무효화' : '긴급 비공개'}
          </button>
        )}
        <button type="button" disabled={busy} onClick={() => changeMode('correct')}>
          저작자 오탈자 정정
        </button>
        <button type="button" disabled={busy} onClick={() => changeMode('review')}>
          권리 재검수
        </button>
        {blocked && checked && (
          <button
            type="button"
            className="adm-primary"
            disabled={busy}
            onClick={() => change('release')}
          >
            재공개
          </button>
        )}
      </div>
      {records && <Evidence api={api} asset={asset} onError={onError} />}
      {mode && (
        <form className="photo-right-form" key={mode} onSubmit={save} onChange={resetCheck}>
          {mode === 'correct' ? (
            <Field label="동일 저작자 이름 정정">
              <input
                name="creatorName"
                required
                maxLength={200}
                defaultValue={asset.creatorName || ''}
              />
            </Field>
          ) : (
            <>
              <RightsFields asset={asset} />
              <label className="photo-confirm">
                <input name="rightsConfirmed" type="checkbox" required />
                원문과 이용 조건을 다시 확인했어요. 차단된 사진은 재검수 후에도 비공개로 유지돼요.
              </label>
            </>
          )}
          <div className="photo-actions">
            <button className="adm-primary" disabled={busy} type="submit">
              {mode === 'review' ? '재검수 저장' : '정정 저장'}
            </button>
            <button type="button" onClick={() => changeMode(mode)} disabled={busy}>
              취소
            </button>
          </div>
        </form>
      )}
      {issue && <p role="alert">{issue}</p>}
    </article>
  );
}

export default function PhotoRights({ city, api, onBack, onUnauthorized }) {
  const [items, setItems] = useState(null);
  const [attempt, setAttempt] = useState(0);
  const [message, setMessage] = useState('');
  function error(e) {
    if (e.status === 401) onUnauthorized();
    else setMessage(e.message);
  }
  useEffect(() => {
    const abort = new AbortController();
    setMessage('');
    setItems(null);
    api
      .photoRights(city.id, abort.signal)
      .then((r) => {
        if (abort.signal.aborted) return;
        // 공개 중인 사진을 먼저 찾을 수 있게 하되, 작업 도중에는 카드가 이동하지 않도록 함.
        const priority = (a) => (a.publiclyVisible ? 0 : a.blockedAt ? 1 : 2);
        setItems([...r.items].sort((a, b) => priority(a) - priority(b)));
      })
      .catch((e) => {
        if (!abort.signal.aborted) error(e);
      });
    return () => abort.abort();
  }, [attempt, city.id, api]);
  return (
    <section className="adm-draft">
      <div className="adm-draft-heading">
        <div>
          <h2>{city.nameKo} 사진 권리·공개 관리</h2>
          <p>일반 초안과 별도로 처리해요. 긴급 비공개는 즉시 적용됩니다.</p>
        </div>
        <button onClick={onBack}>돌아가기</button>
      </div>
      <button type="button" onClick={() => setAttempt((i) => i + 1)}>
        목록 새로고침
      </button>
      {message && <p role="alert">{message}</p>}
      {!items && !message && <p role="status">사진을 확인하고 있어요.</p>}
      {items?.length === 0 && <p>등록된 사진이 없어요.</p>}
      {items?.map((a) => (
        <RightsCard
          key={a.id}
          api={api}
          asset={a}
          onError={error}
          onUpdated={(next) => setItems((old) => old?.map((v) => (v.id === next.id ? next : v)))}
        />
      ))}
    </section>
  );
}
