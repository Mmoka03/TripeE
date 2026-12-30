-- 한 스냅샷에서 현재 공개 본문과 현재 공개 안전정보를 함께 조회함.
-- 입력은 도시 ID 하나임. 공개 가능한 도시만 상세 JSON 한 행으로 만들고 나머지는 결과 행을 반환하지 않음.
WITH visible_city AS (
    SELECT c.id, c.country_id, k.code AS country_code, c.visibility, c.published_revision_id, c.published_safety_revision_id,
           r.tagline, r.published_at,
           jsonb_build_object(
               'id', c.id::text, 'visibility', c.visibility, 'nameKo', r.name_ko, 'nameEn', r.name_en,
               'country', jsonb_build_object('id', k.id::text, 'code', k.code, 'nameKo', k.name_ko, 'nameEn', k.name_en),
               'coordinates', jsonb_build_object('latitude', r.latitude, 'longitude', r.longitude)
           ) AS summary
    FROM city c
    JOIN country k ON k.id = c.country_id
    -- 게시본을 우선하고 게시 이력이 없는 준비 중 도시의 지도 요약에는 초안을 사용함.
    JOIN city_revision r ON r.id = COALESCE(c.published_revision_id, c.draft_revision_id)
    WHERE c.id = :cityId AND c.visibility IN ('PREPARING', 'PUBLIC')
      AND r.name_ko IS NOT NULL AND r.name_en IS NOT NULL
      AND r.latitude IS NOT NULL AND r.longitude IS NOT NULL
), public_city AS (
    -- 준비 중 도시에서 초안의 본문이나 검수 자료가 노출되지 않도록 상세 조회 대상을 공개 도시로 좁힘.
    SELECT * FROM visible_city WHERE visibility = 'PUBLIC'
), selected_content AS (
    SELECT i.id, i.kind, i.display_order, i.title, i.body, i.illustration_code,
           row_number() OVER (PARTITION BY i.kind ORDER BY i.display_order) AS position
    FROM public_city c JOIN content_item i ON i.revision_id = c.published_revision_id
    WHERE i.is_selected
), content AS (
    SELECT i.kind, i.display_order,
           jsonb_build_object('id', i.id::text, 'kind', i.kind, 'title', i.title, 'body', i.body,
               'displayOrder', i.display_order, 'sources', (
                   SELECT jsonb_agg(jsonb_build_object(
                       'sourceDocumentId', d.id::text, 'url', d.url, 'title', d.title, 'publisher', d.publisher,
                       'checkedAt', to_char(s.checked_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                   ) ORDER BY d.id)
                   FROM content_source s JOIN source_document d ON d.id = s.source_document_id
                   WHERE s.content_item_id = i.id AND s.checked_at IS NOT NULL
               )) || CASE WHEN i.kind = 'EXPERIENCE' THEN jsonb_build_object('illustrationCode', i.illustration_code)
                          ELSE '{}'::jsonb END AS item
    FROM selected_content i
    -- 종류별로 순위를 계산하되 대표 경험만 표시 순서대로 최대 세 건을 제공함.
    WHERE i.kind <> 'EXPERIENCE' OR i.position <= 3
), safety_versions AS (
    -- 도시가 가리키는 안전 게시본과 일본의 최신 전국 공지를 구분하여 각각의 공개 항목을 구성함.
    SELECT s.*, 'city' AS scope FROM public_city c JOIN safety_revision s ON s.id=c.published_safety_revision_id
    UNION ALL
    SELECT s.*, 'country' AS scope FROM public_city c JOIN LATERAL (
        SELECT * FROM safety_revision WHERE country_id=c.country_id AND published_at IS NOT NULL
        ORDER BY id DESC LIMIT 1
    ) s ON c.country_code='JP'
), safety_items AS (
    SELECT i.safety_revision_id, i.display_order, jsonb_build_object(
        'id', i.id::text, 'kind', i.kind, 'assessment', i.assessment, 'officialLevel', i.official_level,
        'scopeType', i.scope_type, 'originalScopeText', i.original_scope_text, 'cityCoverage', i.city_coverage,
        'cityScopeNote', i.city_scope_note, 'title', i.title, 'body', i.body, 'displayOrder', i.display_order,
        'reliabilityStatus', CASE WHEN i.reliability_status='ACTIVE' AND EXISTS (
            SELECT 1 FROM safety_source link JOIN safety_source_check chk ON chk.source_document_id=link.source_document_id
            WHERE link.safety_item_id=i.id AND chk.outcome='FAILED' AND chk.checked_at >= link.checked_at
        ) THEN 'RECHECKING' ELSE i.reliability_status END,
        'conflictSummary', i.conflict_summary,
        'effectiveFrom', to_char(i.effective_from AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
        'effectiveUntil', to_char(i.effective_until AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
        -- 효력 기간으로 계산한 표시 상태와 관리자가 재검토해 확정한 종료 상태는 구분함.
        'temporalStatus', CASE WHEN i.effective_from > CURRENT_TIMESTAMP THEN 'UPCOMING'
                               WHEN i.effective_until <= CURRENT_TIMESTAMP THEN 'EXPIRED'
                               ELSE 'CURRENT' END,
        'sources', (
            SELECT jsonb_agg(jsonb_build_object(
                'sourceDocumentId', d.id::text, 'url', d.url, 'title', d.title, 'publisher', d.publisher,
                'publisherType', d.publisher_type, 'channel', d.channel, 'sourcePublishedAt', d.source_published_at,
                'checkedAt', to_char(s.checked_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
            ) ORDER BY d.id)
            FROM safety_source s JOIN source_document d ON d.id = s.source_document_id
            WHERE s.safety_item_id = i.id AND s.checked_at IS NOT NULL
        )) AS item
    FROM safety_versions s JOIN safety_item i ON i.safety_revision_id = s.id
    WHERE i.reliability_status <> 'ENDED'
), public_safety AS (
    SELECT s.scope, jsonb_build_object('revisionId', s.id::text, 'reviewState', s.review_state,
        'publishedAt', to_char(s.published_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
        'items', COALESCE((SELECT jsonb_agg(i.item ORDER BY i.display_order)
            FROM safety_items i WHERE i.safety_revision_id=s.id), '[]'::jsonb)) AS value
    FROM safety_versions s
)
SELECT c.summary || CASE c.visibility
    WHEN 'PREPARING' THEN jsonb_build_object('message', '도시 정보를 준비 중이에요.')
    WHEN 'PUBLIC' THEN jsonb_build_object(
        'revisionId', c.published_revision_id::text, 'tagline', c.tagline,
        'publishedAt', to_char(c.published_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
        'tags', COALESCE((
            SELECT jsonb_agg(jsonb_build_object('id', t.id::text, 'code', t.code, 'labelKo', t.label_ko,
                'labelEn', t.label_en, 'isActive', t.is_active) ORDER BY t.id)
            FROM revision_tag rt JOIN tag t ON t.id = rt.tag_id WHERE rt.revision_id = c.published_revision_id
        ), '[]'),
        -- 권리 검수를 마친 미차단 사진만 노출함. 남은 사진이 없어도 상세 응답은 빈 사진 배열과 본문을 유지함.
        'photos', COALESCE((
            SELECT
                jsonb_agg(jsonb_build_object('assetId', a.id::text, 'imageUrl', '/api/v1/media/photo-assets/' || a.id,
                'largeImageUrl', '/api/v1/media/photo-assets/' || a.id || '/large', 'workTitle', a.work_title,
                'focusX', p.focus_x, 'focusY', p.focus_y,
                'displayOrder', p.display_order, 'altText', p.alt_text, 'caption', p.caption, 'sourceUrl', a.source_url,
                'creatorName', a.creator_name, 'licenseName', a.license_name, 'licenseUrl', a.license_url)
                ORDER BY p.display_order)
            FROM revision_photo p JOIN photo_asset a ON a.id = p.photo_asset_id WHERE p.revision_id = c.published_revision_id
              AND a.rights_checked_at IS NOT NULL AND a.blocked_at IS NULL
        ), '[]'),
        'experiences', COALESCE((SELECT jsonb_agg(item ORDER BY display_order) FROM content WHERE kind = 'EXPERIENCE'), '[]'),
        'visitPeriods', COALESCE((SELECT jsonb_agg(item ORDER BY display_order) FROM content WHERE kind = 'VISIT_PERIOD'), '[]'),
        'arrival', COALESCE((SELECT jsonb_agg(item ORDER BY display_order) FROM content WHERE kind = 'ARRIVAL'), '[]'),
        'localTransport', COALESCE((SELECT jsonb_agg(item ORDER BY display_order) FROM content WHERE kind = 'LOCAL_TRANSPORT'), '[]'),
        'considerations', COALESCE((SELECT jsonb_agg(item ORDER BY display_order) FROM content WHERE kind = 'CONSIDERATION'), '[]'),
        'safety', (SELECT value FROM public_safety WHERE scope='city'),
        'countrySafety', (SELECT value FROM public_safety WHERE scope='country')
    ) END AS detail
FROM visible_city c
