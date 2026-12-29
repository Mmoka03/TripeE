import React, { useEffect, useRef, useState } from 'react';
import { Field, Badge } from './AdminFields';
import { safeLink } from '../publicApi';
import './draft-photos.css';
import { RightsFields, resetCheck } from './PhotoRights';
import { photoMetadata, rightsViolation, focusPoint } from './photoPolicy';

function errorFor(file, info) {
  if (!file?.size) return { field: 'file', message: '사진 파일을 선택해 주세요.' };
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type))
    return { field: 'file', message: 'JPG, PNG, WebP 파일을 선택해 주세요.' };
  if (file.size > 10 * 1024 * 1024)
    return { field: 'file', message: '10 MiB 이하의 사진을 선택해 주세요.' };
  return rightsViolation(info);
}

export function PhotoUpload({ editor, blocked, onClose }) {
  const dialog = useRef(null);
  const [file, setFile] = useState(null);
  const [preview, setPreview] = useState('');
  const [error, setError] = useState('');
  const [sending, setSending] = useState(false);
  const pending = useRef(false);
  useEffect(() => {
    if (!error) return;
    // 오류 안내가 생기거나 화면이 회전해도 포커스가 있는 입력란을 보이게 함.
    const scroll = dialog.current.querySelector('.photo-scroll');
    const observer = new ResizeObserver(() => {
      const active = document.activeElement;
      if (scroll.contains(active)) active.scrollIntoView({ block: 'center', inline: 'nearest' });
    });
    observer.observe(scroll);
    return () => observer.disconnect();
  }, [error]);
  useEffect(() => {
    const node = dialog.current;
    const opener = document.activeElement;
    node.showModal();
    return () => {
      node.close();
      if (opener?.isConnected && opener !== document.body) {
        opener.focus({ preventScroll: true });
        opener.scrollIntoView({ block: 'center', inline: 'nearest' });
      }
    };
  }, []);
  useEffect(() => {
    if (
      !file ||
      !['image/jpeg', 'image/png', 'image/webp'].includes(file.type) ||
      file.size > 10 * 1024 * 1024
    ) {
      setPreview('');
      return;
    }
    const url = URL.createObjectURL(file);
    setPreview(url);
    return () => URL.revokeObjectURL(url);
  }, [file]);
  function close() {
    dialog.current?.close();
    onClose();
  }
  async function add(event) {
    event.preventDefault();
    if (pending.current || blocked) return;
    const data = new FormData(event.currentTarget);
    const value = (key) => data.get(key)?.trim() || null;
    const metadata = photoMetadata(data);
    const issue = errorFor(file, metadata);
    if (issue) {
      setError(issue.message);
      const input = event.currentTarget.elements.namedItem(issue.field);
      input?.focus({ preventScroll: true });
      input?.scrollIntoView({ block: 'center', inline: 'nearest' });
      return;
    }
    pending.current = true;
    setSending(true);
    setError('');
    try {
      const ok = await editor.uploadPhoto(file, metadata, {
        altText: value('altText') || '',
        caption: value('caption') || '',
      });
      if (ok) close();
      else
        setError(
          editor.state.errors.join(' ') || '사진을 추가하지 못했어요. 편집 상태를 확인해 주세요.',
        );
    } finally {
      pending.current = false;
      setSending(false);
    }
  }
  return (
    <dialog
      ref={dialog}
      className="adm-photo-upload"
      aria-labelledby="photo-upload-title"
      onCancel={(event) => {
        event.preventDefault();
        if (!pending.current) close();
      }}
    >
      <form onSubmit={add} noValidate>
        <div className="photo-bar">
          <h3 id="photo-upload-title">사진 추가</h3>
          <button type="button" aria-label="사진 추가 취소" disabled={sending} onClick={close}>
            ×
          </button>
        </div>
        <div className="photo-scroll">
          <fieldset
            disabled={sending}
            onChange={(event) => {
              setError('');
              resetCheck(event);
            }}
          >
            <div className="photo-input-grid">
              <div>
                <Field label="사진 파일 (필수)" hint="JPG, PNG, WebP · 최대 10 MiB, 4천만 화소">
                  <input
                    required
                    name="file"
                    type="file"
                    accept="image/jpeg,image/png,image/webp"
                    onChange={(event) => setFile(event.target.files[0] || null)}
                  />
                </Field>
                {preview && (
                  <img
                    className="photo-preview"
                    src={preview}
                    alt="추가할 사진 미리보기"
                    onError={() => {
                      setPreview('');
                      setError('사진을 미리 볼 수 없어요. 파일을 확인해 주세요.');
                    }}
                  />
                )}
                <Field label="사진 대체 텍스트" hint="게시 전까지 사진 속 장면을 설명해 주세요.">
                  <input name="altText" maxLength={500} />
                </Field>
                <Field label="사진 설명">
                  <input name="caption" maxLength={1000} />
                </Field>
              </div>
              <RightsFields />
            </div>
            <label className="photo-confirm">
              <input type="checkbox" name="rightsConfirmed" required />
              <span>
                원문과 이용 조건을 확인했어요. (필수)
                <small>
                  등록 후 출처와 권리는 도시의 사진 권리·공개 관리에서 수정할 수 있어요.
                </small>
              </span>
            </label>
          </fieldset>
        </div>
        <div className="photo-submit">
          {error || blocked ? (
            <span role="alert">{error || '편집 연결을 확인해 주세요.'}</span>
          ) : (
            <span role="status">
              {sending
                ? '사진을 등록하고 있어요.'
                : '추가 후 초안을 저장해 주세요. 공개는 게시할 때 이뤄져요.'}
            </span>
          )}
          <button type="submit" disabled={sending || blocked} className="adm-primary">
            {sending ? '추가 중…' : '초안에 추가'}
          </button>
        </div>
      </form>
    </dialog>
  );
}

function FocusEditor({ photo, disabled, change, focusProps }) {
  const { focusX = 50, focusY = 50, asset } = photo;
  const coordinates = { left: focusX + '%', top: focusY + '%' };
  function choose(event) {
    if (event.detail === 0) {
      event.currentTarget.closest('.photo-focus')?.querySelector('input[type="range"]')?.focus();
      return;
    }
    const box = event.currentTarget.getBoundingClientRect();
    change(
      focusPoint((event.clientX - box.left) / box.width, (event.clientY - box.top) / box.height),
    );
  }
  return (
    <div className="photo-focus">
      <button type="button" aria-label="사진에서 초점 선택" disabled={disabled} onClick={choose}>
        <img
          className="adm-draft-photo"
          src={safeLink(new URL(asset.imageUrl, location.origin).href)}
          alt={photo.altText || '등록된 도시 사진'}
        />
        <span style={coordinates} aria-hidden="true" />
      </button>
      <p>중요한 부분을 누르거나 아래에서 초점을 조정하세요.</p>
      {[
        ['가로', 'focusX', focusX],
        ['세로', 'focusY', focusY],
      ].map(([name, key, value]) => (
        <label key={key}>
          {name}
          <input
            {...(key === 'focusX' && focusProps)}
            type="range"
            min="0"
            max="100"
            value={value}
            disabled={disabled}
            onChange={(e) => change({ [key]: Number(e.target.value) })}
          />
          <output>{value}%</output>
        </label>
      ))}
      <button type="button" onClick={() => change({ focusX: 50, focusY: 50 })} disabled={disabled}>
        중앙으로
      </button>
      <details>
        <summary>화면별 잘림 확인</summary>
        {['PC', '모바일'].map((type, i) => (
          <div key={type}>
            {type}
            <img
              src={asset.imageUrl}
              alt=""
              style={{
                width: '100%',
                aspectRatio: i ? '378/190' : '460/232',
                objectFit: 'cover',
                objectPosition: focusX + '% ' + focusY + '%',
              }}
            />
          </div>
        ))}
      </details>
    </div>
  );
}

export function PhotoList({ photos, onChange, onAdd, blocked, fieldProps }) {
  const first = Math.min(...photos.map((p) => Number(p.displayOrder)));
  const validOrder =
    photos.every((p) => Number.isInteger(Number(p.displayOrder)) && Number(p.displayOrder) > 0) &&
    new Set(photos.map((p) => Number(p.displayOrder))).size === photos.length;
  function update(index, key, value) {
    onChange(photos.map((p, i) => (i === index ? { ...p, [key]: value } : p)));
  }
  function makeCover(photo) {
    onChange(
      photos
        .map((p) =>
          p === photo
            ? { ...p, displayOrder: first }
            : Number(p.displayOrder) === first
              ? { ...p, displayOrder: photo.displayOrder }
              : p,
        )
        .sort((a, b) => a.displayOrder - b.displayOrder),
    );
  }
  return (
    <>
      <div className="adm-card photo-bar">
        <div>
          <h3>도시 사진 · {photos.length}장</h3>
          <p>
            {photos.length
              ? '새 사진은 마지막에 추가돼요. 노출 순서가 가장 빠른 사진이 대표 사진이에요.'
              : '처음 추가한 사진이 대표 사진이 돼요.'}
          </p>
        </div>
        <button type="button" className="adm-primary" disabled={blocked} onClick={onAdd}>
          사진 추가
        </button>
      </div>
      {photos.map((photo, index) => {
        const { asset } = photo;
        const cover = validOrder && Number(photo.displayOrder) === first;
        return (
          <section key={asset.id} className="adm-card photo-row">
            <div>
              <FocusEditor
                focusProps={fieldProps(`photos.${index}.focus`)}
                photo={photo}
                disabled={blocked}
                change={(point) =>
                  onChange(photos.map((p) => (p === photo ? { ...p, ...point } : p)))
                }
              />
              {asset.duplicate && (
                <p role="status">
                  같은 도시에서 이미 등록한 파일이에요. 중복 게시 여부를 확인해 주세요.
                </p>
              )}
              <div className="photo-credits">
                {safeLink(asset.sourceUrl) && (
                  <a href={safeLink(asset.sourceUrl)} target="_blank" rel="noreferrer">
                    사진 원문 ↗
                  </a>
                )}
                {asset.creatorName && <span>{asset.creatorName}</span>}
                {safeLink(asset.licenseUrl) ? (
                  <a href={safeLink(asset.licenseUrl)} target="_blank" rel="noreferrer">
                    {asset.licenseName || '이용 조건'} ↗
                  </a>
                ) : (
                  <span>{asset.licenseName}</span>
                )}
              </div>
              {asset.usageNote && (
                <details>
                  <summary>이용 근거</summary>
                  <p>{asset.usageNote}</p>
                </details>
              )}
            </div>
            <div>
              <div className="photo-actions">
                {cover ? (
                  <Badge>대표 사진</Badge>
                ) : (
                  <button
                    type="button"
                    disabled={blocked || !validOrder}
                    onClick={() => makeCover(photo)}
                  >
                    대표 사진으로
                  </button>
                )}
                <span>
                  {asset.blockedAt
                    ? '공개 차단 중'
                    : asset.rightsCheckedAt
                      ? '권리 확인 완료'
                      : '권리 확인 필요'}
                </span>
                <button
                  type="button"
                  disabled={blocked}
                  onClick={() => {
                    if (
                      window.confirm(
                        '이 사진을 초안에서 제외할까요? 기존 공개 화면은 게시 전까지 유지돼요.',
                      )
                    )
                      onChange(photos.filter((p) => p !== photo));
                  }}
                >
                  초안에서 제외
                </button>
              </div>
              <Field label="사진 대체 텍스트">
                <input
                  {...fieldProps(`photos.${index}.altText`)}
                  maxLength={500}
                  value={photo.altText ?? ''}
                  onChange={(e) => update(index, 'altText', e.target.value)}
                />
              </Field>
              <Field label="사진 설명">
                <input
                  {...fieldProps(`photos.${index}.caption`)}
                  maxLength={1000}
                  value={photo.caption ?? ''}
                  onChange={(e) => update(index, 'caption', e.target.value)}
                />
              </Field>
              <Field label="사진 노출 순서">
                <input
                  {...fieldProps(`photos.${index}.displayOrder`)}
                  type="number"
                  min={1}
                  max={2147483647}
                  value={photo.displayOrder ?? ''}
                  onChange={(e) => update(index, 'displayOrder', e.target.value)}
                />
              </Field>
            </div>
          </section>
        );
      })}
    </>
  );
}
