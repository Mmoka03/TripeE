import React, { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { Field, Badge } from './AdminFields';
import { DraftSession } from './draftSession';
import {
  changeContentItem,
  contentItemKey,
  contentKinds,
  contentRemovalPrompt,
  linkContentSource,
  newContentItem,
} from './draftModel';
import { safeLink } from '../publicApi';
import AdminPublicationPreview from './AdminPublicationPreview';
import DraftSafetyPanel from './DraftSafetyPanel';
import { IllustrationSummary } from './IllustrationPicker';
import { SourcePicker } from './SafetySourceEditor';
import { PhotoList, PhotoUpload } from './DraftPhotos';
import './admin-draft.css';

const tabs = [
  ['basic', '기본 정보'],
  ['content', '경험·여행 정보'],
  ['photos', '사진 관리'],
  ['safety', '도시 안전정보'],
];
const pendingSource = (form) => form?.querySelector('#draft-panel-content [data-source-entry]');

function reveal(element) {
  if (!element?.isConnected) return;
  const details = element.closest('details');
  if (details) details.open = true;
  element.focus({ preventScroll: true });
  element.scrollIntoView({ block: 'center', inline: 'nearest' });
}

export default function AdminDraftEditor({
  api,
  city,
  adminId,
  onClose,
  onGuardChange,
  justCreated = false,
}) {
  const [editor] = useState(() => new DraftSession(api, city.id));
  const state = useSyncExternalStore(editor.subscribe, editor.snapshot);
  const [tab, setTab] = useState('basic');
  const [addingPhoto, setAddingPhoto] = useState(false);
  const draftForm = useRef(null);
  const heading = useRef(null);
  useEffect(() => {
    heading.current?.focus({ preventScroll: true });
  }, []);
  const notice = useRef(null);
  const result = useRef(null);
  useEffect(() => {
    if (state.publicationUncertain || state.phase === 'published') reveal(result.current);
  }, [state.publicationUncertain, state.phase]);
  useEffect(() => {
    if (!state.errors.length || addingPhoto) return;
    if (!state.invalidField) {
      reveal(notice.current);
      return;
    }
    setTab(state.invalidField.split('.')[0]);
    const frame = requestAnimationFrame(() => {
      const target = draftForm.current?.querySelector(`[data-draft-field="${state.invalidField}"]`);
      reveal(target || notice.current);
    });
    return () => cancelAnimationFrame(frame);
  }, [state.errors, state.invalidField, addingPhoto]);
  const { form } = state;
  const missingKinds = form
    ? Object.keys(contentKinds).filter(
        (kind) =>
          kind !== 'CONSIDERATION' &&
          !form.contentItems.some((item) => item.kind === kind && item.isSelected),
      )
    : [];
  const fieldProps = (key) => ({
    'data-draft-field': key,
    ...(state.invalidField === key && { 'aria-invalid': true, 'aria-describedby': 'draft-error' }),
  });
  const busy = ['loading', 'saving', 'closing', 'previewing', 'publishing', 'uploading'].includes(
    state.phase,
  );
  const writeBlocked =
    state.blocked || state.uncertain || state.connectionError || state.publicationUncertain;
  useEffect(() => {
    editor.open();
    const guard = async () => {
      if (
        editor.running ||
        ((editor.state.dirty || pendingSource(draftForm.current)) &&
          !window.confirm('저장하지 않은 수정 내용이 있어요. 저장하지 않고 나갈까요?'))
      )
        return false;
      return editor.close();
    };
    onGuardChange(guard);
    const beforeUnload = (event) => {
      if (editor.state.dirty || pendingSource(draftForm.current) || editor.running) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    window.addEventListener('beforeunload', beforeUnload);
    const restored = () => {
      if (!editor.running && editor.state.phase === 'editing') editor.heartbeat();
    };
    window.addEventListener('tripee:session-restored', restored);
    return () => {
      window.removeEventListener('tripee:session-restored', restored);
      window.removeEventListener('beforeunload', beforeUnload);
      onGuardChange(() => true);
      editor.dispose();
    };
  }, [editor, onGuardChange]);
  async function close() {
    if (
      busy ||
      ((state.dirty || pendingSource(draftForm.current)) &&
        !window.confirm('저장하지 않은 수정 내용이 있어요. 마지막 저장본만 남기고 나갈까요?'))
    )
      return;
    if (await editor.close()) onClose();
  }
  function reload() {
    if (
      (state.dirty || pendingSource(draftForm.current)) &&
      !window.confirm(
        '현재 입력 대신 서버의 마지막 저장본을 불러올까요? 저장하지 않은 입력은 사라집니다.',
      )
    )
      return;
    editor.open();
  }
  function submit(preview = false) {
    if (pendingSource(draftForm.current)) {
      editor.update({
        errors: [
          '작성 중인 출처를 먼저 저장해 항목에 연결하거나 등록을 취소해 주세요. 초안은 아직 저장되지 않았어요.',
        ],
        invalidField: 'content.pending',
        message: '',
      });
      return;
    }
    if (preview) editor.preparePublication();
    else editor.save();
  }
  function navigateTabs(event) {
    const index = tabs.findIndex(([key]) => key === tab);
    const next = {
      ArrowLeft: index - 1,
      ArrowRight: index + 1,
      ArrowUp: index - 1,
      ArrowDown: index + 1,
      Home: 0,
      End: tabs.length - 1,
    }[event.key];
    if (next === undefined) return;
    event.preventDefault();
    const [key] = tabs[(next + tabs.length) % tabs.length];
    setTab(key);
    document.getElementById('draft-tab-' + key)?.focus();
  }
  const field = (key, value) => editor.change((previous) => ({ ...previous, [key]: value }));
  function addContent(kind) {
    const item = newContentItem(form.contentItems, kind);
    if (!Number.isInteger(item.displayOrder) || item.displayOrder > 2147483647) {
      editor.update({ errors: [contentKinds[kind] + '의 기존 노출 순서를 먼저 조정해주세요.'] });
      return;
    }
    field('contentItems', [...form.contentItems, item]);
  }
  function removeContent(item, section) {
    const prompt =
      contentRemovalPrompt(item) ||
      (section.querySelector('[data-source-entry]') &&
        '작성 중인 출처와 함께 항목 추가를 취소할까요?');
    if (prompt && !window.confirm(prompt)) return;
    field(
      'contentItems',
      form.contentItems.filter((entry) => entry !== item),
    );
  }
  const itemChange = (index, key, value) =>
    editor.change((previous) => ({
      ...previous,
      contentItems: changeContentItem(previous.contentItems, index, key, value),
    }));
  const sourceChange = (index, sourceIndex, key, value) =>
    editor.change((previous) => ({
      ...previous,
      contentItems: previous.contentItems.map((item, i) =>
        i !== index
          ? item
          : {
              ...item,
              sources: item.sources.map((source, s) =>
                s !== sourceIndex
                  ? source
                  : {
                      ...source,
                      [key]: value,
                      ...(key === 'evidenceNote' ? { reviewAction: 'KEEP' } : {}),
                    },
              ),
            },
      ),
    }));
  if (state.publicationUncertain)
    return (
      <section className="adm-card adm-draft-result" role="alert" ref={result} tabIndex={-1}>
        <h2>
          {city.nameKo || city.nameEn} · 도시 #{city.id}
        </h2>
        <p>{state.message}</p>
        <button onClick={close} disabled={busy}>
          목록에서 게시 결과 확인
        </button>
      </section>
    );
  if (state.phase === 'published')
    return (
      <section
        className="adm-card adm-draft-result"
        aria-label="도시 게시 완료"
        ref={result}
        tabIndex={-1}
      >
        <h2>{justCreated ? '도시를 공개했어요' : '공개 도시에 반영했어요'}</h2>
        <p role="status">
          {state.publishedCity.nameKo || city.nameKo} (도시 #{city.id})
          {justCreated ? ' 정보를 지도에서 확인할 수 있어요.' : '의 수정 내용을 게시했어요.'}{' '}
          편집권도 반납했습니다.
        </p>
        <div className="adm-actions">
          <button onClick={close}>도시 목록으로</button>
          <a
            className="adm-api-link"
            href={`/?city=${encodeURIComponent(city.id)}`}
            target="_blank"
            rel="noopener noreferrer"
          >
            공개 화면 확인 ↗
          </a>
        </div>
      </section>
    );
  return (
    <section className="adm-draft" aria-label="도시 초안 편집">
      <div className="adm-draft-heading">
        <div>
          <h2 ref={heading} tabIndex={-1}>
            {city.draftNameKo || city.draftNameEn || city.nameKo || city.nameEn} 초안 · 도시 #
            {city.id}
          </h2>
          {justCreated ? (
            <p role="status">
              비공개 초안을 만들었어요. 도시 목록에서 언제든 이어서 작성할 수 있어요.
            </p>
          ) : (
            <p>초안 저장 → 게시 전 확인 → 공개 도시에 반영 순서로 진행하세요.</p>
          )}
        </div>
        <button onClick={close} disabled={busy}>
          ← 도시 목록으로
        </button>
      </div>
      {state.errors.length > 0 && (
        <div className="adm-message error" role="alert" id="draft-error" ref={notice} tabIndex={-1}>
          <ul>
            {state.errors.map((error) => (
              <li key={error}>{error}</li>
            ))}
          </ul>
        </div>
      )}
      {state.message && (
        <p className="adm-message" role="status">
          {state.message}
        </p>
      )}
      {state.phase === 'locked' && (
        <div className="adm-card">
          <h3>편집 중인 창이 있어요</h3>
          <p>
            {state.lockView.owner.displayName} 관리자가 편집 중입니다. 연결이 끊기면 최대 5분 후
            편집권이 만료돼요.
          </p>
          {state.lockView.owner.id === adminId && (
            <>
              <p>
                같은 로그인 세션에서만 마지막 저장본부터 이어서 편집할 수 있어요. 재개하면 이전 창은
                저장할 수 없어요. 새로 로그인했다면 편집권 만료 후 다시 확인해 주세요.
              </p>
              <button className="adm-primary" onClick={() => editor.open(true)}>
                이 창에서 본인 편집 재개
              </button>
            </>
          )}
          <button onClick={() => editor.open()}>편집 상태 다시 확인</button>
        </div>
      )}
      {state.phase === 'error' && <button onClick={() => editor.open()}>초안 다시 불러오기</button>}
      {busy && (
        <p role="status">
          {state.phase === 'uploading'
            ? '사진을 등록하고 있어요.'
            : state.phase === 'saving'
              ? '초안을 저장하고 있어요.'
              : state.phase === 'previewing'
                ? '게시 조건과 저장 내용을 확인하고 있어요.'
                : state.phase === 'publishing'
                  ? '공개 도시에 반영하고 있어요.'
                  : state.phase === 'closing'
                    ? '편집권을 반납하고 있어요.'
                    : '초안과 편집권을 확인하고 있어요.'}
        </p>
      )}
      {form && (
        <>
          <div className="adm-draft-status">
            <Badge>{state.dirty ? '저장하지 않은 변경 있음' : '저장본과 동일'}</Badge>
            <span>마지막 저장 {new Date(form.updatedAt).toLocaleString('ko-KR')}</span>
            <span>편집 연결은 1분마다 확인해요.</span>
          </div>
          {(state.blocked || state.uncertain) && (
            <div className="adm-notice">
              <p>
                {state.uncertain
                  ? '저장 결과 또는 초안 버전을 다시 확인해야 해요. 현재 입력은 화면에 남겨두었습니다.'
                  : '현재 편집권으로 저장할 수 없어요. 필요한 입력은 복사한 뒤 마지막 저장본을 다시 불러오세요.'}
              </p>
              <button onClick={reload} disabled={busy || state.publicationUncertain}>
                저장본 다시 불러오기
              </button>
            </div>
          )}
          {state.connectionError && !state.blocked && (
            <button onClick={() => editor.heartbeat()}>편집 연결 다시 확인</button>
          )}
          {state.preview && (
            <AdminPublicationPreview
              cityId={city.id}
              preview={state.preview}
              tags={state.tags}
              busy={busy}
              disabled={writeBlocked}
              onCancel={() => editor.update({ preview: null })}
              onPublish={() => {
                if (
                  window.confirm(
                    `${form.nameKo || form.nameEn} (도시 #${city.id})의 저장된 초안 전체를 공개 도시에 반영할까요?`,
                  )
                )
                  editor.publish();
              }}
            />
          )}
          <div hidden={Boolean(state.preview)}>
            <div
              className="adm-draft-tabs"
              role="tablist"
              aria-label="초안 항목"
              onKeyDown={navigateTabs}
            >
              {tabs.map(([key, label]) => (
                <button
                  id={`draft-tab-${key}`}
                  type="button"
                  role="tab"
                  tabIndex={tab === key ? 0 : -1}
                  aria-selected={tab === key}
                  aria-controls={`draft-panel-${key}`}
                  key={key}
                  onClick={() => setTab(key)}
                >
                  {label}
                </button>
              ))}
            </div>
            {addingPhoto && (
              <PhotoUpload
                editor={editor}
                blocked={writeBlocked}
                onClose={() => setAddingPhoto(false)}
              />
            )}
            <form
              ref={draftForm}
              className="adm-draft-form"
              noValidate
              onSubmit={(event) => {
                event.preventDefault();
                submit();
              }}
            >
              <fieldset disabled={busy}>
                {tab === 'safety' && (
                  <div id="draft-panel-safety" role="tabpanel" aria-labelledby="draft-tab-safety">
                    <DraftSafetyPanel
                      api={api}
                      cityId={city.id}
                      editor={editor}
                      form={form}
                      blocked={writeBlocked}
                    />
                  </div>
                )}
                <div
                  id="draft-panel-basic"
                  role="tabpanel"
                  aria-labelledby="draft-tab-basic"
                  hidden={tab !== 'basic'}
                >
                  <section className="adm-card">
                    <h3>기본 정보</h3>
                    <p>
                      {city.country.nameKo} · {city.country.nameEn}
                    </p>
                    <div className="adm-grid two">
                      <Field label="도시 한글명">
                        <input
                          {...fieldProps('basic.nameKo')}
                          maxLength={150}
                          value={form.nameKo || ''}
                          onChange={(e) => field('nameKo', e.target.value)}
                        />
                      </Field>
                      <Field label="도시 영문명">
                        <input
                          {...fieldProps('basic.nameEn')}
                          maxLength={150}
                          value={form.nameEn || ''}
                          onChange={(e) => field('nameEn', e.target.value)}
                        />
                      </Field>
                    </div>
                    <Field label="한 줄 소개">
                      <textarea
                        {...fieldProps('basic.tagline')}
                        rows={2}
                        maxLength={200}
                        value={form.tagline || ''}
                        onChange={(e) => field('tagline', e.target.value)}
                      />
                    </Field>
                    <div className="adm-grid two">
                      {[
                        ['latitude', '위도', 90],
                        ['longitude', '경도', 180],
                      ].map(([key, label, max]) => (
                        <Field label={label} key={key} hint={`-${max} ~ ${max}`}>
                          <input
                            {...fieldProps('basic.' + key)}
                            inputMode="decimal"
                            value={form.coordinates[key]}
                            onChange={(e) =>
                              field('coordinates', { ...form.coordinates, [key]: e.target.value })
                            }
                          />
                          {state.invalidField === 'basic.' + key && (
                            <small className="adm-field-error">{state.errors[0]}</small>
                          )}
                        </Field>
                      ))}
                    </div>
                    <h3>도시 태그</h3>
                    <div className="adm-draft-tags">
                      {state.tags.map((tag) => (
                        <label key={tag.id}>
                          <input
                            type="checkbox"
                            checked={form.tagIds.includes(tag.id)}
                            disabled={!tag.isActive && !state.savedTagIds.includes(tag.id)}
                            onChange={(e) =>
                              field(
                                'tagIds',
                                e.target.checked
                                  ? [...form.tagIds, tag.id]
                                  : form.tagIds.filter((id) => id !== tag.id),
                              )
                            }
                          />
                          {tag.labelKo} · {tag.labelEn}
                          {!tag.isActive && ' (비활성)'}
                        </label>
                      ))}
                    </div>
                    <p className="adm-hint">
                      도시 안전정보 탭에서 안전 문안과 출처를 함께 편집할 수 있어요.
                    </p>
                  </section>
                </div>
                <div
                  id="draft-panel-content"
                  role="tabpanel"
                  aria-labelledby="draft-tab-content"
                  hidden={tab !== 'content'}
                >
                  <section className="adm-card" aria-label="경험·여행 정보 추가">
                    <h3>여행 정보 추가</h3>
                    <p role="status">
                      {missingKinds.length
                        ? '아직 선택하지 않은 필수 항목 · ' +
                          missingKinds.map((kind) => contentKinds[kind]).join(', ')
                        : '필수 항목 4종을 모두 선택했어요. 각 항목의 문안과 출처를 확인해 주세요.'}
                    </p>
                    <div className="adm-actions">
                      {Object.entries(contentKinds).map(([kind, label]) => (
                        <button
                          key={kind}
                          type="button"
                          disabled={writeBlocked}
                          onClick={() => addContent(kind)}
                        >
                          {label} 추가{kind === 'CONSIDERATION' && ' (선택)'}
                        </button>
                      ))}
                    </div>
                  </section>
                  {tab === 'content' && !state.preview && (
                    <IllustrationSummary
                      items={form.contentItems}
                      onChange={itemChange}
                      disabled={busy || writeBlocked}
                    />
                  )}
                  <p className="adm-notice">
                    문안을 수정하면 해당 출처는 다시 검토해야 해요. 근거를 실제로 대조한 경우에만
                    확인 표시를 선택하세요.
                  </p>
                  {form.contentItems.map((item, index) => (
                    <section
                      className="adm-card"
                      key={contentItemKey(item)}
                      aria-label={`${contentKinds[item.kind]} ${index + 1}`}
                    >
                      <div className="adm-actions adm-content-heading">
                        <h3>{contentKinds[item.kind]}</h3>
                        <button
                          type="button"
                          disabled={writeBlocked}
                          onClick={(e) => removeContent(item, e.currentTarget.closest('section'))}
                        >
                          {item.id === null ? '추가 취소' : '항목 삭제'}
                        </button>
                      </div>
                      <Field label="제목">
                        <input
                          {...fieldProps(`content.${index}.title`)}
                          autoFocus={item.id === null}
                          maxLength={200}
                          value={item.title || ''}
                          onChange={(e) => itemChange(index, 'title', e.target.value)}
                        />
                      </Field>
                      <Field label="본문 · 최대 3,000자">
                        <textarea
                          {...fieldProps(`content.${index}.body`)}
                          rows={5}
                          maxLength={3000}
                          value={item.body || ''}
                          onChange={(e) => itemChange(index, 'body', e.target.value)}
                        />
                      </Field>
                      <div className="adm-grid two">
                        <Field label="같은 종류 내 노출 순서">
                          <input
                            {...fieldProps(`content.${index}.displayOrder`)}
                            type="number"
                            min={1}
                            max={2147483647}
                            step={1}
                            value={item.displayOrder}
                            onChange={(e) => itemChange(index, 'displayOrder', e.target.value)}
                          />
                        </Field>
                        {item.kind === 'EXPERIENCE' && (
                          <label className="adm-check">
                            <input
                              type="checkbox"
                              checked={item.isSelected}
                              onChange={(e) => itemChange(index, 'isSelected', e.target.checked)}
                            />
                            대표 경험으로 선정
                          </label>
                        )}
                      </div>
                      <fieldset disabled={writeBlocked}>
                        <SourcePicker
                          api={api}
                          linked={item.sources}
                          onEntryEnd={() => {
                            if (editor.state.invalidField === 'content.pending')
                              editor.update({ errors: [] });
                          }}
                          onSelect={(doc) =>
                            itemChange(index, 'sources', linkContentSource(item.sources, doc))
                          }
                        />
                        <details open={item.sources.some((source) => !source.checkedAt)}>
                          <summary>연결된 출처 {item.sources.length}개 · 근거 검토</summary>
                          {item.sources.map((source, s) => (
                            <div className="adm-draft-source" key={source.sourceDocument.id}>
                              <a
                                href={safeLink(source.sourceDocument.url)}
                                target="_blank"
                                rel="noopener noreferrer"
                              >
                                {source.sourceDocument.title} ↗
                              </a>
                              <Field label="근거 메모">
                                <textarea
                                  {...fieldProps(`content.${index}.evidenceNote.${s}`)}
                                  rows={3}
                                  maxLength={4000}
                                  value={source.evidenceNote || ''}
                                  onChange={(e) =>
                                    sourceChange(index, s, 'evidenceNote', e.target.value)
                                  }
                                />
                              </Field>
                              <label className="adm-check">
                                <input
                                  type="checkbox"
                                  checked={source.reviewAction === 'CONFIRM'}
                                  onChange={(e) =>
                                    sourceChange(
                                      index,
                                      s,
                                      'reviewAction',
                                      e.target.checked ? 'CONFIRM' : 'KEEP',
                                    )
                                  }
                                />
                                현재 문구와 원문 근거를 대조했음
                              </label>
                              <small>
                                마지막 확인:{' '}
                                {source.checkedAt
                                  ? new Date(source.checkedAt).toLocaleDateString('ko-KR')
                                  : '미확인'}{' '}
                                · 문구나 근거 변경 시 기존 확인 기록은 해제됩니다.
                              </small>
                              <button
                                type="button"
                                onClick={() => {
                                  if (
                                    (source.evidenceNote ||
                                      source.checkedAt ||
                                      source.reviewAction === 'CONFIRM') &&
                                    !window.confirm(
                                      '출처 연결을 해제하면 이 항목의 근거 메모와 확인 기록이 함께 빠져요. 연결을 해제할까요?',
                                    )
                                  )
                                    return;
                                  itemChange(
                                    index,
                                    'sources',
                                    item.sources.filter((entry) => entry !== source),
                                  );
                                }}
                              >
                                출처 연결 해제
                              </button>
                            </div>
                          ))}
                        </details>
                      </fieldset>
                    </section>
                  ))}
                </div>
                <div
                  id="draft-panel-photos"
                  role="tabpanel"
                  aria-labelledby="draft-tab-photos"
                  hidden={tab !== 'photos'}
                >
                  <PhotoList
                    fieldProps={fieldProps}
                    photos={form.photos}
                    blocked={busy || writeBlocked}
                    onChange={(photos) => field('photos', photos)}
                    onAdd={() => setAddingPhoto(true)}
                  />
                </div>
              </fieldset>
              <div className="adm-draft-footer">
                <span className={state.errors.length ? 'adm-field-error' : undefined}>
                  {state.errors[0] ||
                    state.message ||
                    (state.dirty ? '수정 내용을 저장해주세요.' : '공개 정보는 변경되지 않았어요.')}
                </span>
                <div className="adm-draft-actions">
                  <button type="submit" disabled={busy || !state.dirty || writeBlocked}>
                    초안 저장
                  </button>
                  <button
                    type="button"
                    className="adm-primary"
                    disabled={busy || writeBlocked}
                    onClick={() => submit(true)}
                  >
                    {state.dirty ? '저장 후 게시 전 확인' : '게시 전 확인'}
                  </button>
                </div>
              </div>
            </form>
          </div>
        </>
      )}
    </section>
  );
}
