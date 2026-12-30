-- 초안 편집 버전과 기준 안전정보 ID를 함께 읽어 일반 수정과 독립 게시의 충돌을 구분함.
-- 도시 ID가 가리키는 미게시 초안 한 건을 관리자용 JSON으로 조립함. 현재 초안이 없으면 결과 행도 없음.
SELECT jsonb_build_object(
  'cityId', c.id::text, 'revisionId', r.id::text, 'revisionNo', r.revision_no,
  'editVersion', r.edit_version::text, 'nameKo', r.name_ko, 'nameEn', r.name_en,
  'coordinates', CASE WHEN r.latitude IS NULL THEN NULL ELSE jsonb_build_object(
    'latitude', r.latitude, 'longitude', r.longitude) END,
  'tagline', r.tagline, 'baseSafetyRevisionId', r.base_safety_revision_id::text,
  'tagIds', COALESCE((SELECT jsonb_agg(t.tag_id::text ORDER BY t.tag_id)
    FROM revision_tag t WHERE t.revision_id = r.id), '[]'::jsonb),
  -- 사진의 권리 상태는 자산에서 읽고 초점·순서·설명은 이번 초안에 연결된 값으로 읽음.
  'photos', COALESCE((SELECT jsonb_agg(jsonb_build_object(
    'asset', jsonb_build_object('id', a.id::text, 'cityId', a.city_id::text,
      'imageUrl', '/api/v1/media/photo-assets/' || a.id, 'sourceUrl', a.source_url,
      'creatorName', a.creator_name, 'licenseName', a.license_name, 'licenseUrl', a.license_url,
      'usageNote', a.usage_note, 'rightsCheckedAt', to_char(a.rights_checked_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), 'blockedAt', to_char(a.blocked_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), 'workTitle', a.work_title),
    'focusX', p.focus_x, 'focusY', p.focus_y,
    'displayOrder', p.display_order, 'altText', p.alt_text, 'caption', p.caption)
    ORDER BY p.display_order) FROM revision_photo p JOIN photo_asset a ON a.id=p.photo_asset_id
    WHERE p.revision_id = r.id), '[]'::jsonb),
  -- 편집을 이어갈 때 미선정 항목과 아직 확인하지 않은 출처도 복원할 수 있도록 모두 포함함.
  'contentItems', COALESCE((SELECT jsonb_agg(jsonb_build_object(
    'id', i.id::text, 'kind', i.kind, 'title', i.title, 'body', i.body,
    'displayOrder', i.display_order, 'isSelected', i.is_selected,
    'sources', COALESCE((SELECT jsonb_agg(jsonb_build_object(
      'sourceDocument', jsonb_build_object('id', d.id::text, 'url', d.url, 'title', d.title,
        'publisher', d.publisher, 'createdAt', to_char(d.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), 'publisherType', d.publisher_type,
        'channel', d.channel, 'sourcePublishedAt', to_char(d.source_published_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')),
      'evidenceNote', s.evidence_note, 'checkedAt', to_char(s.checked_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
      'checkedBy', CASE WHEN a.id IS NULL THEN NULL ELSE
        jsonb_build_object('id', a.id::text, 'displayName', a.display_name) END) ORDER BY d.id)
      FROM content_source s JOIN source_document d ON d.id=s.source_document_id
      LEFT JOIN admin_account a ON a.id=s.checked_by WHERE s.content_item_id=i.id), '[]'::jsonb))
    || CASE WHEN i.kind='EXPERIENCE' THEN jsonb_build_object('illustrationCode', i.illustration_code)
            ELSE '{}'::jsonb END
    ORDER BY i.kind, i.display_order) FROM content_item i WHERE i.revision_id=r.id), '[]'::jsonb),
  -- 안전정보 미수정은 null로 유지함. 빈 항목을 명시적으로 저장한 안전 초안과 구분해야 함.
  'safetyDraft', CASE WHEN r.draft_safety_revision_id IS NULL THEN NULL ELSE (
    SELECT jsonb_build_object('revisionId', sr.id::text, 'reviewState', sr.review_state,
      'items', COALESCE((SELECT jsonb_agg(jsonb_build_object(
        'id', si.id::text, 'kind', si.kind, 'assessment', si.assessment,
        'officialLevel', si.official_level, 'scopeType', si.scope_type,
        'originalScopeText', si.original_scope_text, 'cityCoverage', si.city_coverage,
        'cityScopeNote', si.city_scope_note, 'title', si.title, 'body', si.body,
        'displayOrder', si.display_order, 'effectiveFrom', to_char(si.effective_from AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
        'effectiveUntil', to_char(si.effective_until AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
        'reliabilityStatus', si.reliability_status, 'conflictSummary', si.conflict_summary,
        'exceptionReason', si.exception_reason,
        'sources', COALESCE((SELECT jsonb_agg(jsonb_build_object(
          'sourceDocument', jsonb_build_object('id', d.id::text, 'url', d.url,
            'title', d.title, 'publisher', d.publisher, 'createdAt', to_char(d.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
            'publisherType', d.publisher_type, 'channel', d.channel, 'sourcePublishedAt', to_char(d.source_published_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')),
          'evidenceNote', ss.evidence_note, 'evidenceExcerpt', ss.evidence_excerpt, 'checkedAt', to_char(ss.checked_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
          'checkedBy', CASE WHEN a.id IS NULL THEN NULL ELSE
            jsonb_build_object('id', a.id::text, 'displayName', a.display_name) END) ORDER BY d.id)
          FROM safety_source ss JOIN source_document d ON d.id=ss.source_document_id
          LEFT JOIN admin_account a ON a.id=ss.checked_by WHERE ss.safety_item_id=si.id), '[]'::jsonb))
      ORDER BY si.display_order) FROM safety_item si WHERE si.safety_revision_id=sr.id), '[]'::jsonb))
    FROM safety_revision sr WHERE sr.id=r.draft_safety_revision_id) END,
  'updatedAt', to_char(r.updated_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), 'updatedBy',
    jsonb_build_object('id', updater.id::text, 'displayName', updater.display_name)) AS draft
FROM city c JOIN city_revision r ON r.id=c.draft_revision_id
JOIN admin_account updater ON updater.id=r.updated_by
WHERE c.id=:cityId AND r.published_at IS NULL
