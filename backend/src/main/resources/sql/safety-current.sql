jsonb_build_object(
    -- 도시와 국가 조회에서 공유하는 표현식으로, 게시본이 없으면 버전은 null이고 검토 상태는 미확인임.
    'revisionId', sr.id::text,
    'reviewState', COALESCE(sr.review_state, 'UNVERIFIED'),
    'publishedAt', to_char(sr.published_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'publishedBy', CASE WHEN a.id IS NULL THEN NULL ELSE
        jsonb_build_object('id', a.id::text, 'displayName', a.display_name)
    END,
    'items', COALESCE((
        SELECT jsonb_agg(
            jsonb_build_object(
                'id', i.id::text,
                'kind', i.kind,
                'assessment', i.assessment,
                'officialLevel', i.official_level,
                'scopeType', i.scope_type,
                'originalScopeText', i.original_scope_text,
                'cityCoverage', i.city_coverage,
                'cityScopeNote', i.city_scope_note,
                'title', i.title,
                'body', i.body,
                'displayOrder', i.display_order,
                'effectiveFrom', to_char(i.effective_from AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                'effectiveUntil', to_char(i.effective_until AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                'reliabilityStatus', i.reliability_status,
                'conflictSummary', i.conflict_summary,
                'exceptionReason', i.exception_reason,
                'sources', COALESCE((
                    SELECT jsonb_agg(
                        jsonb_build_object(
                            'sourceDocument', jsonb_build_object(
                                'id', d.id::text,
                                'url', d.url,
                                'title', d.title,
                                'publisher', d.publisher,
                                'publisherType', d.publisher_type,
                                'channel', d.channel,
                                'sourcePublishedAt', to_char(d.source_published_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                                'createdAt', to_char(d.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                            ),
                            'evidenceNote', ss.evidence_note,
                            'evidenceExcerpt', ss.evidence_excerpt,
                            'checkedAt', to_char(ss.checked_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
                            'checkedBy', CASE WHEN reviewer.id IS NULL THEN NULL ELSE
                                jsonb_build_object('id', reviewer.id::text, 'displayName', reviewer.display_name)
                            END
                        ) ORDER BY d.id
                    )
                    FROM safety_source ss
                    JOIN source_document d ON d.id = ss.source_document_id
                    LEFT JOIN admin_account reviewer ON reviewer.id = ss.checked_by
                    WHERE ss.safety_item_id = i.id
                ), '[]'::jsonb)
            ) ORDER BY i.display_order
        )
        FROM safety_item i
        WHERE i.safety_revision_id = sr.id
    ), '[]'::jsonb)
)
