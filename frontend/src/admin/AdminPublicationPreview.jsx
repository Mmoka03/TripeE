import React, { useEffect, useRef } from 'react';
import { contentKinds, publicPreviewItems } from './draftModel';
import { safeLink } from '../publicApi';
import { reliabilityStatuses } from '../safetyLabels';
import ExperienceList from '../ExperienceList';
import { experienceArt } from '../experienceArt';

function violationLabel(violation, draft) {
  const [, field, index, child] = violation.path.split('/');
  if (field === 'contentItems') {
    const item = draft.contentItems[Number(index)];
    return item
      ? `${contentKinds[item.kind]} · ${item.title || '제목 미입력'}${child === 'sources' ? ' · 출처' : ''}`
      : contentKinds[violation.code.replace('REQUIRED_', '')] || '여행 정보';
  }
  if (field === 'photos') return index === undefined ? '사진' : `사진 ${Number(index) + 1}`;
  return (
    {
      nameKo: '도시 한글명',
      nameEn: '도시 영문명',
      coordinates: '좌표',
      tagline: '한 줄 소개',
      safetyDraft: '안전정보',
    }[field] || '게시 정보'
  );
}

export default function AdminPublicationPreview({
  cityId,
  preview,
  tags,
  busy,
  disabled,
  onPublish,
  onCancel,
}) {
  const heading = useRef(null);
  useEffect(() => {
    heading.current?.focus();
  }, [preview]);
  const { draft, effectiveSafety, canPublish, violations } = preview;
  const content = publicPreviewItems(draft.contentItems);
  const experiences = content.filter((item) => item.kind === 'EXPERIENCE');
  const art = experienceArt(experiences);
  const experienceCount = draft.contentItems.filter(
    (item) => item.kind === 'EXPERIENCE' && item.isSelected,
  ).length;
  return (
    <section className="adm-card adm-publication-preview" aria-labelledby="publication-heading">
      <h3 id="publication-heading" ref={heading} tabIndex={-1}>
        게시 내용 확인 · 도시 #{cityId}
      </h3>
      <p>저장된 초안 전체를 공개 화면에 반영합니다. 아직 게시하지 않았어요.</p>
      {canPublish ? (
        <p className="adm-notice">
          필수 게시 조건을 충족했어요. 아래 내용과 출처를 확인한 뒤 게시해주세요.
        </p>
      ) : (
        <div className="adm-message error" role="alert">
          <strong>다음 항목을 보완해야 게시할 수 있어요.</strong>
          <ul>
            {violations.map((violation, i) => (
              <li key={i}>
                <strong>{violationLabel(violation, draft)}</strong>: {violation.message}
              </li>
            ))}
          </ul>
        </div>
      )}
      <h4>
        {draft.nameKo || '한글명 미입력'} · {draft.nameEn || '영문명 미입력'}
      </h4>
      <p>{draft.tagline || '한 줄 소개 미입력'}</p>
      <p className="adm-hint">
        태그:{' '}
        {tags
          .filter((tag) => draft.tagIds.includes(tag.id))
          .map((tag) => tag.labelKo)
          .join(' · ') || '없음'}
        <br />
        좌표:{' '}
        {draft.coordinates
          ? `${draft.coordinates.latitude}, ${draft.coordinates.longitude}`
          : '미입력'}
      </p>
      <div className="adm-publication-photos">
        {[...draft.photos]
          .filter((photo) => !photo.asset.blockedAt)
          .sort((a, b) => a.displayOrder - b.displayOrder)
          .map((photo) => (
            <figure key={photo.asset.id}>
              <img
                src={safeLink(new URL(photo.asset.imageUrl, location.origin).href)}
                style={{
                  objectFit: 'cover',
                  objectPosition: (photo.focusX ?? 50) + '% ' + (photo.focusY ?? 50) + '%',
                  aspectRatio: '460/232',
                  height: 'auto',
                }}
                alt={photo.altText || '대체 텍스트 미입력'}
              />
              <figcaption>{photo.caption || photo.altText || '설명 미입력'}</figcaption>
              <small>
                {photo.asset.creatorName || '저작자 미확인'} ·{' '}
                {photo.asset.licenseName || '이용 근거 메모'} ·{' '}
                {photo.asset.rightsCheckedAt ? '권리 확인 완료' : '권리 확인 필요'}
              </small>
            </figure>
          ))}
      </div>
      {draft.photos.some((photo) => photo.asset.blockedAt) && (
        <p className="adm-notice">
          공개 차단한 사진은 게시 후에도 보이지 않아요. 사진 권리·공개 관리에서 별도로 재공개해
          주세요.
        </p>
      )}
      {experienceCount > 3 && (
        <p className="adm-hint">
          선정한 대표 경험 {experienceCount}개 중 노출 순서가 앞선 3개를 공개해요.
        </p>
      )}
      {experiences.length > 0 && (
        <section className="adm-experience-preview" aria-label="대표 경험 미리보기">
          <h4>
            대표 경험 · 삽화 {art.count}/{experiences.length}
          </h4>
          {art.duplicates.size > 0 && (
            <p className="art-warning">
              같은 삽화를 사용한 항목이 있어요. 그대로 게시할 수 있어요.
            </p>
          )}
          <ExperienceList items={experiences} preview />
        </section>
      )}
      {content.map((item) => (
        <article key={item.id}>
          {item.kind === 'EXPERIENCE' ? (
            <strong>{item.title || '제목 미입력'} · 출처</strong>
          ) : (
            <>
              <span className="adm-hint">{contentKinds[item.kind]}</span>
              <h4>{item.title || '제목 미입력'}</h4>
              <p className="adm-publication-body">{item.body || '본문 미입력'}</p>
            </>
          )}
          <ul>
            {item.sources.map((source) => (
              <li key={source.sourceDocument.id}>
                <a
                  href={safeLink(source.sourceDocument.url)}
                  target="_blank"
                  rel="noopener noreferrer"
                >
                  {source.sourceDocument.title} ↗
                </a>
                {' · '}
                {source.checkedAt ? '검토됨' : '재검토 필요'}
              </li>
            ))}
          </ul>
        </article>
      ))}
      <article>
        <h4>함께 표시될 안전정보</h4>
        <p>
          {
            {
              UNVERIFIED: '미확인 — 안전하다는 뜻은 아니에요.',
              PARTIAL: '일부 확인',
              CHECKED: '확인됨',
            }[effectiveSafety.reviewState]
          }
        </p>
        {effectiveSafety.items
          .filter((item) => item.reliabilityStatus !== 'ENDED')
          .map((item) => (
            <div key={item.id || item.displayOrder}>
              <strong>{item.title}</strong>
              <p>{reliabilityStatuses[item.reliabilityStatus || 'ACTIVE']}</p>
              <p className="adm-publication-body">{item.body}</p>
              {item.conflictSummary && <p>출처별 차이 · {item.conflictSummary}</p>}
            </div>
          ))}
        <small>게시 시 서버가 최신 안전정보와 충돌 여부를 다시 확인합니다.</small>
      </article>
      <div className="adm-actions">
        <button type="button" onClick={onCancel} disabled={busy}>
          편집으로 돌아가기
        </button>
        <button
          type="button"
          className="adm-primary"
          disabled={busy || disabled || !canPublish}
          onClick={onPublish}
        >
          {busy ? '처리 중…' : '공개 도시에 반영'}
        </button>
      </div>
    </section>
  );
}
