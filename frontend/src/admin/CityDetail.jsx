import React, { useEffect, useRef, useState } from 'react';
import AdminDraftEditor from './AdminDraftEditor';
import AdminSafetyEditor from './AdminSafetyEditor';
import PhotoRights from './PhotoRights';
import CityAudit from './CityAudit';
import { Badge } from './AdminFields';
import { locationLabel } from './cityCreation';
import { draftName } from './cityList';
import { runCityAction } from './cityLifecycle';
import './city-detail.css';

const stateNames = { PUBLIC: '공개', HIDDEN: '비공개', PREPARING: '준비 중' };
const descriptions = {
  PUBLIC: '지도와 검색에서 도시를 찾고 상세 정보를 볼 수 있어요.',
  HIDDEN: '지도와 검색에 표시되지 않고 상세 링크도 열리지 않아요.',
  PREPARING: '지도와 검색에는 표시되고 상세에는 준비 중 안내가 나와요.',
};
const actions = {
  PREPARING: {
    label: '준비 중으로 전환',
    description: descriptions.PREPARING,
    done: '준비 중으로 전환했어요.',
  },
  HIDDEN: {
    label: '비공개로 전환',
    description:
      '도시의 공개를 중단해요. 게시본과 초안은 남고, 다시 공개하려면 게시 전 확인을 거쳐야 해요.',
    done: '비공개로 전환했어요.',
  },
  DISCARD: {
    label: '초안 폐기',
    description:
      '저장한 수정 초안과 그 안의 안전정보 수정본을 지워요. 현재 게시본과 공개 상태는 유지되고, 폐기한 초안은 복원할 수 없어요.',
    done: '수정 초안을 폐기했어요. 게시본과 공개 상태는 그대로예요.',
  },
  DELETE: {
    label: '도시 삭제',
    description:
      '도시와 게시본, 초안, 사진, 도시 안전정보를 삭제해요. 변경 이력과 보관 중인 사진 증빙은 남아요. 삭제한 도시는 복원할 수 없어요.',
  },
};

function ConfirmAction({ city, action, onConfirm, onCancel, busy }) {
  const modal = useRef(null);
  const [typed, setTyped] = useState('');
  const removing = action === 'DELETE';
  const valid = !removing || typed.trim() === city.id;
  const details = actions[action];
  useEffect(() => {
    const node = modal.current;
    const opener = document.activeElement;
    node.showModal();
    return () => {
      node.close();
      if (opener?.isConnected) opener.focus({ preventScroll: true });
    };
  }, []);
  return (
    <dialog
      ref={modal}
      aria-labelledby="city-action-title"
      aria-describedby="city-action-description"
      className="city-confirm"
      onCancel={(event) => {
        event.preventDefault();
        if (!busy) onCancel();
      }}
    >
      <p className="city-context">
        {city.country.nameKo} · #{city.id} · {locationLabel(city)}
      </p>
      <h2 id="city-action-title">
        {nameOf(city)} · {details.label}
      </h2>
      <p id="city-action-description">{details.description}</p>
      {action === 'PREPARING' && (
        <p>
          {city.publishedRevisionId ? '기존 게시본' : '저장된 초안'}의 도시명과 위치를 사용해요.
        </p>
      )}
      {removing && (
        <label className="adm-field">
          <span>
            도시 번호를 숫자로 입력해 주세요.
            <strong className="city-confirm-name">{city.id}</strong>
          </span>
          <input
            name="cityConfirmation"
            inputMode="numeric"
            autoComplete="off"
            spellCheck={false}
            disabled={busy}
            value={typed}
            onChange={(e) => setTyped(e.target.value)}
          />
          {typed && !valid && <small role="status">입력한 내용이 일치하지 않아요.</small>}
        </label>
      )}
      <div className="adm-actions">
        <button disabled={busy} onClick={onCancel}>
          취소
        </button>
        <button
          className={removing || action === 'DISCARD' ? 'adm-danger' : 'adm-primary'}
          disabled={!valid || busy}
          onClick={onConfirm}
        >
          {busy ? '처리 중…' : removing ? '영구 삭제' : details.label}
        </button>
      </div>
    </dialog>
  );
}

const nameOf = (city) => city?.nameKo || city?.nameEn || '이름 미등록';

export default function CityDetail({
  api,
  id,
  onBack,
  onVisibilityChange,
  onUnauthorized,
  adminId,
  onGuardChange,
  initialMode,
}) {
  const [snapshot, setSnapshot] = useState(null);
  const [failure, setFailure] = useState(null);
  const [notice, setNotice] = useState('');
  const [message, setMessage] = useState('');
  const [attempt, setAttempt] = useState(0);
  const [editing, setEditing] = useState(initialMode);
  const [action, setAction] = useState(null);
  const [busy, setBusy] = useState(false);
  const [removed, setRemoved] = useState(false);
  const request = useRef(null);
  const panel = useRef(null);
  const city = snapshot?.data;
  const alternateName = city && draftName(city);
  const lastName = useRef('');
  const cityTitle = city ? nameOf(city) : lastName.current;
  const missing = failure?.status === 404;
  const archive = removed || missing;
  function reload() {
    setFailure(null);
    setMessage('');
    setSnapshot(null);
    setAttempt((v) => v + 1);
  }
  useEffect(() => {
    const controller = new AbortController();
    const timeout = setTimeout(() => {
      controller.abort();
      setFailure(new Error('도시 조회가 지연되고 있어요. 연결 상태를 확인해 주세요.'));
    }, 20000);
    api
      .cityVersion(id, controller.signal)
      .then((result) => {
        if (controller.signal.aborted) return;
        lastName.current = nameOf(result.data);
        setSnapshot(result);
      })
      .catch((error) => {
        if (controller.signal.aborted) return;
        if (error.status === 401) onUnauthorized(error);
        else setFailure(error);
      })
      .finally(() => clearTimeout(timeout));
    return () => {
      clearTimeout(timeout);
      controller.abort();
    };
  }, [api, id, attempt, onUnauthorized]);
  useEffect(() => {
    if (editing) return;
    const focus = panel.current?.querySelector('[data-feedback],h2');
    if (focus) {
      window.scrollTo(0, 0);
      focus.focus({ preventScroll: true });
    }
  }, [snapshot, editing, removed, failure, message, notice]);
  useEffect(() => {
    if (editing) return;
    const warn = (event) => {
      if (request.current) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    onGuardChange(() => !request.current);
    window.addEventListener('beforeunload', warn);
    return () => {
      window.removeEventListener('beforeunload', warn);
      onGuardChange(() => true);
    };
  }, [editing, onGuardChange]);
  useEffect(() => () => request.current?.abort(), []);
  function exitTool() {
    if (!archive) {
      setNotice('');
      reload();
    }
    setEditing(null);
  }
  async function confirm() {
    if (request.current || !action || !snapshot) return;
    const controller = new AbortController();
    request.current = controller;
    setBusy(true);
    setNotice('');
    // 편집권 발급·반납 응답까지 지연돼도 관리자가 화면에 갇히지 않게 함.
    const timeout = setTimeout(() => {
      if (controller.signal.aborted) return;
      controller.abort();
      request.current = null;
      setAction(null);
      setBusy(false);
      setMessage(
        '응답이 늦어 처리 결과를 확인하지 못했어요. 다시 실행하기 전에 최신 상태와 변경 이력을 확인해 주세요.',
      );
    }, 30000);
    try {
      const result = await runCityAction(api, snapshot, action, controller.signal, adminId);
      if (controller.signal.aborted) return;
      if (action === 'DELETE') {
        setRemoved(true);
        onVisibilityChange(null);
      } else {
        if (action !== 'DISCARD') onVisibilityChange(action);
        setNotice(
          actions[action].done +
            (result.releaseFailed
              ? ' 편집권 반납을 확인하지 못했어요. 잠시 뒤 편집을 다시 시도해 주세요.'
              : ''),
        );
        reload();
      }
    } catch (error) {
      if (controller.signal.aborted) return;
      if (error.status === 401) return onUnauthorized(error);
      const note =
        error.kind === 'unknown'
          ? '요청 결과를 확인하지 못했어요. 다시 실행하기 전에 최신 상태와 변경 이력을 확인해 주세요.'
          : error.kind === 'changed'
            ? '다른 작업으로 도시 정보가 바뀌었어요. 최신 상태를 확인하고 다시 선택해 주세요.'
            : error.kind === 'locked'
              ? '이 도시의 편집권이 사용 중이에요. 편집을 마친 후 다시 확인해 주세요.'
              : error.kind === 'missing'
                ? '도시 또는 초안을 찾을 수 없어요. 최신 상태를 확인해 주세요.'
                : error.message;
      setMessage(
        note +
          (error.releaseFailed
            ? ' 편집권 반납을 확인하지 못했어요. 마지막 갱신 후 5분이 지나면 자동으로 풀려요.'
            : ''),
      );
    } finally {
      clearTimeout(timeout);
      if (request.current === controller) request.current = null;
      if (!controller.signal.aborted) {
        setBusy(false);
        setAction(null);
      }
    }
  }
  if (editing === 'audit')
    return (
      <CityAudit
        api={api}
        cityId={id}
        cityLabel={cityTitle}
        onBack={exitTool}
        onUnauthorized={onUnauthorized}
      />
    );
  if (city && editing === 'rights')
    return <PhotoRights api={api} city={city} onBack={exitTool} onUnauthorized={onUnauthorized} />;
  if (city && editing === 'safety')
    return (
      <AdminSafetyEditor
        api={api}
        cityId={id}
        label={cityTitle + ' · #' + id}
        onClose={exitTool}
        onGuardChange={onGuardChange}
        onUnauthorized={onUnauthorized}
      />
    );
  if (city && editing === 'draft')
    return (
      <AdminDraftEditor
        api={api}
        city={city}
        adminId={adminId}
        onGuardChange={onGuardChange}
        onClose={onBack}
      />
    );
  const prepared = !!(city?.nameKo && city?.nameEn && city?.coordinates);
  const canEdit = city?.draftRevisionId || city?.publishedRevisionId;
  const discard = city?.draftRevisionId && city?.publishedRevisionId;
  const reviewHistory = () => {
    window.scrollTo(0, 0);
    setEditing('audit');
  };
  const operation = (key) => (
    <button className={key === 'DELETE' ? 'adm-danger-text' : ''} onClick={() => setAction(key)}>
      {actions[key].label}
    </button>
  );
  return (
    <section ref={panel} className="adm-api-detail city-manage" aria-labelledby="city-heading">
      <div className="city-nav">
        <button onClick={onBack}>← 도시 목록으로</button>
        {!archive && (city || failure) && <button onClick={reviewHistory}>변경 이력</button>}
      </div>
      {notice && (
        <p className="city-feedback" data-feedback="" role="status" tabIndex={-1}>
          {notice}
        </p>
      )}
      {message && (
        <div className="city-feedback problem" role="alert" tabIndex={-1} data-feedback="">
          <span>{message}</span>
          <button onClick={reload}>최신 상태 확인</button>
        </div>
      )}
      {archive ? (
        <div className="adm-card">
          <h2 id="city-heading" tabIndex={-1}>
            {cityTitle && cityTitle + ' · '}#{id}
          </h2>
          <p role="status">
            {removed ? '도시를 삭제했어요.' : '현재 도시를 찾을 수 없어요.'} 도시 번호로 변경 이력을
            확인할 수 있어요.
          </p>
          <button className="adm-primary" onClick={reviewHistory}>
            {removed ? '삭제 이력 보기' : '변경 이력'}
          </button>
        </div>
      ) : !city ? (
        <div className="adm-card">
          <h2 id="city-heading" tabIndex={-1}>
            도시 정보
          </h2>
          {failure ? (
            <div role="alert">
              <p>{failure.message}</p>
              <button onClick={reload}>다시 시도</button>
            </div>
          ) : (
            <p role="status">도시를 불러오는 중이에요.</p>
          )}
        </div>
      ) : (
        <div className="adm-card city-record">
          <div className="city-identity">
            <div>
              <p className="city-context">
                {city.country.nameKo} · #{id} · {locationLabel(city)}
              </p>
              <h2 id="city-heading" tabIndex={-1}>
                {cityTitle}
              </h2>
              {city.nameKo && city.nameEn && <p className="city-context">{city.nameEn}</p>}
              {alternateName && <p className="city-context">초안명 · {alternateName}</p>}
            </div>
            {message ? (
              <Badge>상태 확인 필요</Badge>
            ) : (
              <Badge tone={city.visibility === 'PUBLIC' ? 'green' : ''}>
                {stateNames[city.visibility]}
              </Badge>
            )}
          </div>
          {!message && (
            <>
              <div className="city-row">
                <div>
                  <h3>도시 정보</h3>
                  <p>
                    {!canEdit
                      ? '저장된 초안이나 게시본이 없어요. 변경 이력을 확인해 주세요.'
                      : city.draftRevisionId
                        ? discard
                          ? '수정 중인 초안이 있어요. 게시하기 전까지 기존 게시본은 유지돼요.'
                          : '첫 게시를 준비하고 있어요. 이 도시의 유일한 초안은 폐기할 수 없어요.'
                        : '게시본을 복사해 새 초안을 만들 수 있어요.'}
                  </p>
                </div>
                <div className="adm-actions">
                  {canEdit && (
                    <button className="adm-primary" onClick={() => setEditing('draft')}>
                      {city.draftRevisionId ? '초안 이어서 편집' : '수정 초안 만들기'}
                    </button>
                  )}
                  {discard && operation('DISCARD')}
                </div>
              </div>
              <div className="city-row">
                <div>
                  <h3>지도 노출</h3>
                  <p>{descriptions[city.visibility]}</p>
                  {city.visibility !== 'PUBLIC' && canEdit && (
                    <p>
                      {city.publishedRevisionId ? '다시 공개하려면' : '처음 공개하려면'} 초안에서
                      게시 전 확인을 거쳐 게시하세요.
                    </p>
                  )}
                  {!prepared && city.visibility === 'HIDDEN' && (
                    <p>준비 중으로 표시하려면 한글명·영문명과 위치를 먼저 저장하세요.</p>
                  )}
                </div>
                <div className="adm-actions">
                  {city.visibility === 'PUBLIC' && (
                    <a
                      className="adm-api-link"
                      href={'/?city=' + encodeURIComponent(id)}
                      target="_blank"
                      rel="noopener noreferrer"
                    >
                      공개 화면 보기 ↗
                    </a>
                  )}
                  {city.visibility !== 'PREPARING' && prepared && operation('PREPARING')}
                  {city.visibility !== 'HIDDEN' && operation('HIDDEN')}
                </div>
              </div>
              <div className="city-row">
                <div>
                  <h3>안전정보와 사진</h3>
                  <p>도시 정보 게시와 별도로 관리해요.</p>
                </div>
                <div className="adm-actions">
                  <button onClick={() => setEditing('safety')}>도시 안전정보 검토·게시</button>
                  <button onClick={() => setEditing('rights')}>사진 권리·공개 관리</button>
                </div>
              </div>
            </>
          )}
        </div>
      )}
      {!archive && city && !message && (
        <div className="city-remove">
          <span>
            {city.visibility === 'HIDDEN'
              ? '도시를 삭제하면 복원할 수 없어요.'
              : '도시를 잠시 숨기려면 비공개로 전환하세요.'}
          </span>
          {operation('DELETE')}
        </div>
      )}
      {action && (
        <ConfirmAction
          action={action}
          city={city}
          onCancel={() => setAction(null)}
          onConfirm={confirm}
          busy={busy}
        />
      )}
    </section>
  );
}
