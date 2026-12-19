import React, { useEffect, useState, useSyncExternalStore } from 'react';
import { Field, Badge } from './AdminFields';
import { DraftSession } from './draftSession';
import { contentKinds } from './draftModel';
import { safeLink } from '../publicApi';
import AdminPublicationPreview from './AdminPublicationPreview';
import DraftSafetyPanel from './DraftSafetyPanel';
import { IllustrationSummary } from './IllustrationPicker';
import { PhotoList, PhotoUpload } from './DraftPhotos';
import './admin-draft.css';

export default function AdminDraftEditor({ api, city, adminId, onClose, onGuardChange }) {
  const [editor] = useState(() => new DraftSession(api, city.id));
  const state = useSyncExternalStore(editor.subscribe, editor.snapshot);
  const [tab, setTab] = useState('basic');
  const { form } = state;
  const [addingPhoto, setAddingPhoto] = useState(false);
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
        (editor.state.dirty &&
          !window.confirm('저장하지 않은 수정 내용이 있어요. 저장하지 않고 나갈까요?'))
      )
        return false;
      return editor.close();
    };
    onGuardChange(guard);
    const beforeUnload = (event) => {
      if (editor.state.dirty || editor.running) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    window.addEventListener('beforeunload', beforeUnload);
    return () => {
      window.removeEventListener('beforeunload', beforeUnload);
      onGuardChange(() => true);
      editor.dispose();
    };
  }, [editor, onGuardChange]);
  async function close() {
    if (
      busy ||
      (state.dirty &&
        !window.confirm('저장하지 않은 수정 내용이 있어요. 마지막 저장본만 남기고 나갈까요?'))
    )
      return;
    if (await editor.close()) onClose();
  }
  function reload() {
    if (
      state.dirty &&
      !window.confirm(
        '현재 입력 대신 서버의 마지막 저장본을 불러올까요? 저장하지 않은 입력은 사라집니다.',
      )
    )
      return;
    editor.open();
  }
  const field = (key, value) => editor.change((previous) => ({ ...previous, [key]: value }));
  const itemChange = (index, key, value) =>
    editor.change((previous) => ({
      ...previous,
      contentItems: previous.contentItems.map((item, i) =>
        i !== index
          ? item
          : {
              ...item,
              [key]: value,
              sources: ['title', 'body'].includes(key)
                ? item.sources.map((source) => ({ ...source, reviewAction: 'KEEP' }))
                : item.sources,
            },
      ),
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
  if (state.phase === 'published')
    return (
      <section className="adm-card" aria-label="도시 게시 완료">
        <h2>공개 도시에 반영했어요</h2>
        <p role="status">
          {state.publishedCity.nameKo || city.nameKo}의 수정 내용을 게시했어요. 편집권도
          반납했습니다.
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
          <h2>{city.nameKo || city.nameEn} 초안</h2>
          <p>초안 저장 → 게시 전 확인 → 공개 도시에 반영 순서로 진행하세요.</p>
        </div>
        <button onClick={close} disabled={busy}>
          ← 도시 목록으로
        </button>
      </div>
      {state.errors.length > 0 && (
        <div className="adm-message error" role="alert">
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
          {state.publicationUncertain && (
            <div className="adm-notice" role="alert">
              <p>
                게시 응답을 받지 못해 반영 여부를 확인할 수 없어요. 중복 게시를 막기 위해 다시
                요청하지 않습니다. 도시 목록으로 돌아가 게시본과 공개 화면을 확인해주세요.
              </p>
              <button onClick={close} disabled={busy}>
                도시 목록에서 결과 확인
              </button>
            </div>
          )}
          {state.connectionError && !state.blocked && (
            <button onClick={() => editor.heartbeat()}>편집 연결 다시 확인</button>
          )}
          {state.preview && (
            <AdminPublicationPreview
              preview={state.preview}
              tags={state.tags}
              busy={busy}
              disabled={writeBlocked}
              onCancel={() => editor.update({ preview: null })}
              onPublish={() => {
                if (
                  window.confirm(
                    `${form.nameKo || form.nameEn}의 저장된 초안 전체를 공개 도시에 반영할까요?`,
                  )
                )
                  editor.publish();
              }}
            />
          )}
          <div hidden={Boolean(state.preview)}>
            <div className="adm-draft-tabs" role="tablist" aria-label="초안 항목">
              {[
                ['basic', '기본 정보'],
                ['content', '경험·여행 정보'],
                ['photos', '사진 관리'],
                ['safety', '도시 안전정보'],
              ].map(([key, label]) => (
                <button
                  id={`draft-tab-${key}`}
                  type="button"
                  role="tab"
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
              className="adm-draft-form"
              noValidate
              onSubmit={(event) => {
                event.preventDefault();
                editor.save();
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
                          maxLength={150}
                          value={form.nameKo || ''}
                          onChange={(e) => field('nameKo', e.target.value)}
                        />
                      </Field>
                      <Field label="도시 영문명">
                        <input
                          maxLength={150}
                          value={form.nameEn || ''}
                          onChange={(e) => field('nameEn', e.target.value)}
                        />
                      </Field>
                    </div>
                    <Field label="한 줄 소개">
                      <textarea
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
                            inputMode="decimal"
                            value={form.coordinates[key]}
                            onChange={(e) =>
                              field('coordinates', { ...form.coordinates, [key]: e.target.value })
                            }
                          />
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
                      key={item.id}
                      aria-label={`${contentKinds[item.kind]} ${index + 1}`}
                    >
                      <h3>{contentKinds[item.kind]}</h3>
                      <Field label="제목">
                        <input
                          maxLength={200}
                          value={item.title || ''}
                          onChange={(e) => itemChange(index, 'title', e.target.value)}
                        />
                      </Field>
                      <Field label="본문 · 최대 3,000자">
                        <textarea
                          rows={5}
                          maxLength={3000}
                          value={item.body || ''}
                          onChange={(e) => itemChange(index, 'body', e.target.value)}
                        />
                      </Field>
                      <div className="adm-grid two">
                        <Field label="같은 종류 내 노출 순서">
                          <input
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
                      <details>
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
                          </div>
                        ))}
                      </details>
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
                    photos={form.photos}
                    blocked={busy || writeBlocked}
                    onChange={(photos) => field('photos', photos)}
                    onAdd={() => setAddingPhoto(true)}
                  />
                </div>
              </fieldset>
              <div className="adm-draft-footer">
                <span>
                  {state.dirty ? '수정 내용을 저장해주세요.' : '공개 정보는 변경되지 않았어요.'}
                </span>
                <div className="adm-draft-actions">
                  <button type="submit" disabled={busy || !state.dirty || writeBlocked}>
                    초안 저장
                  </button>
                  <button
                    type="button"
                    className="adm-primary"
                    disabled={busy || writeBlocked}
                    onClick={() => editor.preparePublication()}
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
